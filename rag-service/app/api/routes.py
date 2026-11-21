"""API 路由: 文档入库 / 问答(同步+SSE 流式) / 检索 / 配置 / 评测。"""
import json
import logging
import os
import uuid

from fastapi import APIRouter, Depends, File, Form, Header, HTTPException, UploadFile
from fastapi.responses import StreamingResponse

from app.core.config import get_settings
from app.models.schemas import (
    AgentResearchRequest,
    ChatRequest,
    ChatResponse,
    EvalBatchRequest,
    EvalBatchResponse,
    IngestResult,
    IngestTextRequest,
    LlmOnlyRequest,
    RetrievalRequest,
    WikiCompileRequest,
    WikiPageIndexRequest,
    WikiPageRemoveRequest,
    WikiSearchRequest,
)
from app.embedding.factory import get_embedding_provider
from app.evaluation.runner import EvaluationRunner
from app.llm.factory import get_llm_provider
from app.rag.pipeline import ChatHistoryItem, RagParams, RagPipeline
from app.rag.retriever import Retriever
from app.vectorstore.chroma_store import get_vector_store

logger = logging.getLogger("cyber-rag.api")


async def verify_internal_token(
    x_internal_token: str | None = Header(default=None, alias="X-Internal-Token"),
) -> None:
    """内部令牌校验: Java 后端调用 RAG 服务需携带一致令牌。"""
    token = get_settings().rag_internal_token
    if token and x_internal_token != token:
        raise HTTPException(status_code=401, detail="内部令牌校验失败")


router = APIRouter(prefix="/api", dependencies=[Depends(verify_internal_token)])


def _rag_params(req: ChatRequest) -> RagParams:
    """ChatRequest → RagParams(含 Adaptive 与知识层增强开关)。"""
    return RagParams(
        top_k=req.top_k,
        temperature=req.temperature,
        score_threshold=req.score_threshold,
        enable_reranker=req.enable_reranker,
        rerank_top_n=req.rerank_top_n,
        retrieval_strategy=req.retrieval_strategy,
        history_window=req.history_window,
        adaptive=req.adaptive,
        entity_boost=req.entity_boost,
        rerank_gating=req.rerank_gating,
        dynamic_context=req.dynamic_context,
        use_caches=req.use_caches,
        wiki=req.wiki,
        graph=req.graph,
    )


# =====================================================================
# 文档入库
# =====================================================================
@router.post("/ingest/file", response_model=IngestResult)
async def ingest_file_endpoint(
    file: UploadFile = File(...),
    knowledge_base_id: int = Form(...),
    document_id: int = Form(...),
    filename: str | None = Form(default=None),
    chunk_size: int | None = Form(default=None),
    chunk_overlap: int | None = Form(default=None),
    chunk_mode: str = Form(default="fixed"),
):
    """文件上传入库: 由 Java 后端在文档状态流转中调用。"""
    from app.api.ingest_service import ingest_file

    settings = get_settings()
    # 随机文件名 + 白名单扩展名, 防目录穿越与恶意文件
    # filename: Java 后端显式传递的原始文件名(优先); 否则回退 multipart 文件名
    original_name = os.path.basename(filename or file.filename or "unnamed")
    ext = os.path.splitext(original_name)[1].lower()
    if ext not in {".pdf", ".txt", ".md", ".markdown", ".docx"}:
        raise HTTPException(status_code=422, detail=f"不支持的文件类型: {ext}")

    upload_dir = os.path.abspath(settings.upload_dir)
    os.makedirs(upload_dir, exist_ok=True)
    stored_name = f"{uuid.uuid4().hex}{ext}"
    stored_path = os.path.join(upload_dir, stored_name)
    try:
        size = 0
        with open(stored_path, "wb") as out:
            while chunk := await file.read(1024 * 1024):
                size += len(chunk)
                if size > settings.max_file_size_mb * 1024 * 1024:
                    raise HTTPException(status_code=413, detail=f"文件超过 {settings.max_file_size_mb}MB 限制")
                out.write(chunk)
        result = ingest_file(
            file_path=stored_path,
            filename=original_name,
            knowledge_base_id=knowledge_base_id,
            document_id=document_id,
            chunk_size=chunk_size,
            chunk_overlap=chunk_overlap,
            chunk_mode=chunk_mode,
        )
        return IngestResult(
            chunk_count=result["chunk_count"],
            char_count=result["char_count"],
            document_id=document_id,
            knowledge_base_id=knowledge_base_id,
        )
    except HTTPException:
        raise
    except Exception as e:
        logger.exception("文件入库失败: %s", original_name)
        raise HTTPException(status_code=500, detail=f"入库失败: {e}")
    finally:
        # 入库后清理临时文件(向量库已持久化语义)
        try:
            os.remove(stored_path)
        except OSError:
            pass


@router.post("/ingest/text", response_model=IngestResult)
async def ingest_text_endpoint(req: IngestTextRequest):
    from app.api.ingest_service import ingest_text

    result = ingest_text(
        text=req.text,
        document_name=req.document_name,
        source=req.source or req.document_name,
        knowledge_base_id=req.knowledge_base_id,
        document_id=req.document_id,
        chunk_size=req.chunk_size,
        chunk_overlap=req.chunk_overlap,
        chunk_mode=req.chunk_mode,
    )
    return IngestResult(
        chunk_count=result["chunk_count"],
        char_count=result["char_count"],
        document_id=req.document_id,
        knowledge_base_id=req.knowledge_base_id,
    )


@router.delete("/ingest/document/{knowledge_base_id}/{document_id}")
async def delete_document_vectors(knowledge_base_id: int, document_id: int):
    from app.rag.caches import bump_kb_version

    get_vector_store().delete_by_document(knowledge_base_id, document_id)
    bump_kb_version(knowledge_base_id)  # KB 变更 → 版本号递增 → 检索缓存失效
    return {"code": 0, "message": "ok", "data": None}


@router.delete("/ingest/collection/{knowledge_base_id}")
async def delete_collection(knowledge_base_id: int):
    from app.rag.caches import bump_kb_version

    get_vector_store().delete_collection(knowledge_base_id)
    bump_kb_version(knowledge_base_id)
    return {"code": 0, "message": "ok", "data": None}


@router.get("/ingest/stats/{knowledge_base_id}")
async def ingest_stats(knowledge_base_id: int):
    store = get_vector_store()
    return {
        "code": 0,
        "message": "ok",
        "data": {
            "chunkCount": store.count(knowledge_base_id),
            "documentCount": store.document_count(knowledge_base_id),
        },
    }


# =====================================================================
# 问答
# =====================================================================
@router.post("/chat/query", response_model=ChatResponse)
async def chat_query(req: ChatRequest):
    """RAG 增强问答(同步)。"""
    if req.stream:
        # 兼容: 显式 stream=true 时由调用方改用 /chat/stream(此处仍同步返回)
        pass
    pipeline = RagPipeline()
    history = [ChatHistoryItem(role=h.role, content=h.content) for h in req.history]
    result = pipeline.rag_chat(req.question, req.knowledge_base_ids, _rag_params(req), history)
    return ChatResponse(**result.to_dict())


@router.post("/chat/stream")
def chat_stream(req: ChatRequest):
    """RAG 增强问答(SSE 流式)。

    同步 def + 同步生成器: StreamingResponse 迭代时自动放入线程池,
    阻塞式 LLM 流式读取不会卡事件循环。事件格式:
      data: {"type":"analysis",  "analysis":{...}, "route":{...}}
      data: {"type":"retrieval", "sources":[...], "confidence":{...}}
      data: {"type":"delta", "text":"..."}   ×N
      data: {"type":"done", "result":{完整 ChatResponse 字段}}
    """
    pipeline = RagPipeline()
    history = [ChatHistoryItem(role=h.role, content=h.content) for h in req.history]
    params = _rag_params(req)

    def sse_gen():
        try:
            for event in pipeline.rag_chat_stream(req.question, req.knowledge_base_ids, params, history):
                yield f"data: {json.dumps(event, ensure_ascii=False)}\n\n"
        except Exception as e:  # 流中途异常: 以 error 事件收尾, 前端可提示
            logger.exception("SSE 流式问答异常")
            yield f"data: {json.dumps({'type': 'error', 'message': str(e)[:200]}, ensure_ascii=False)}\n\n"

    return StreamingResponse(
        sse_gen(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "X-Accel-Buffering": "no",  # 反向代理不缓冲, 保证逐 token 到达
            "Connection": "keep-alive",
        },
    )


@router.post("/chat/llm-only", response_model=ChatResponse)
async def chat_llm_only(req: LlmOnlyRequest):
    """对照组: 仅 LLM 直接回答。"""
    pipeline = RagPipeline()
    result = pipeline.llm_only_chat(req.question, RagParams(temperature=req.temperature))
    return ChatResponse(**result.to_dict())


# =====================================================================
# 检索调试
# =====================================================================
@router.post("/retrieval/search")
async def retrieval_search(req: RetrievalRequest):
    retriever = Retriever()
    chunks = retriever.retrieve(
        query=req.question,
        knowledge_base_ids=[int(k) for k in req.knowledge_base_ids],
        top_k=req.top_k,
        score_threshold=req.score_threshold,
        enable_reranker=req.enable_reranker,
        rerank_top_n=req.rerank_top_n,
        retrieval_strategy=req.retrieval_strategy,
    )
    return {
        "code": 0,
        "message": "ok",
        "data": {"question": req.question, "chunks": [c.to_dict() for c in chunks]},
    }


# =====================================================================
# 运行时信息(不含任何密钥)
# =====================================================================
@router.get("/config")
async def runtime_config():
    settings = get_settings()
    embedding_info: dict
    try:
        embedding_info = get_embedding_provider().info()
    except Exception:
        embedding_info = {"provider": settings.embedding_provider, "model": settings.embedding_model,
                          "dimension": settings.embedding_dimension}
    llm_info: dict
    try:
        llm = get_llm_provider()
        llm_info = {"provider": llm.name, "model": llm.model}
    except Exception:
        llm_info = {"provider": "openai-compatible", "model": settings.llm_model, "error": "LLM 未配置"}
    cache_stats: dict
    try:
        from app.rag.caches import cache_stats

        cache_stats = cache_stats()
    except Exception:
        cache_stats = {}
    return {
        "code": 0,
        "message": "ok",
        "data": {
            "embedding": embedding_info,
            "llm": llm_info,
            "reranker": {"enabled": settings.reranker_enabled, "model": settings.reranker_model},
            "vectorStore": {"type": "chroma", "persistDir": settings.chroma_persist_dir},
            "retrieval": {"strategy": settings.retrieval_strategy},
            "adaptive": {
                "enabled": settings.adaptive_enabled,
                "entityBoost": settings.entity_boost_enabled,
                "thresholds": {
                    "rerankConfidence": settings.rerank_confidence_threshold,
                    "scoreMargin": settings.rerank_score_margin_threshold,
                    "agreement": settings.rerank_agreement_threshold,
                    "complexity": settings.complexity_threshold,
                    "fastPathTop1": settings.fast_path_top1_min,
                    "fastPathMargin": settings.fast_path_margin_min,
                },
                "contextBudget": {
                    "maxTokens": settings.max_context_tokens,
                    "minChunks": settings.min_context_chunks,
                    "maxChunks": settings.max_context_chunks,
                },
                "smallToLarge": {
                    "parentChunkSize": settings.parent_chunk_size,
                    "childChunkSize": settings.child_chunk_size,
                    "childChunkOverlap": settings.child_chunk_overlap,
                },
            },
            "caches": cache_stats,
            "defaults": {
                "chunkSize": settings.default_chunk_size,
                "chunkOverlap": settings.default_chunk_overlap,
                "topK": settings.default_top_k,
                "temperature": settings.default_temperature,
                "scoreThreshold": settings.default_score_threshold,
            },
        },
    }


# =====================================================================
# 评测
# =====================================================================
@router.post("/evaluation/batch", response_model=EvalBatchResponse)
def evaluation_batch(req: EvalBatchRequest):
    """批量评测: 真实运行并返回逐题结果与汇总指标。

    注意保持同步 def: run_batch 为阻塞式长任务(逐题调用 LLM),
    同步函数会被 FastAPI 放入线程池执行, 避免卡死事件循环导致问答不可用。
    """
    runner = EvaluationRunner(pipeline=RagPipeline())
    results, agg = runner.run_batch(req)
    return EvalBatchResponse(
        results=results,
        metrics=agg,  # type: ignore[arg-type]
    )


# =====================================================================
# CYBERRAG X: Wiki 知识编译与索引
# =====================================================================
@router.post("/wiki/compile")
def wiki_compile(req: WikiCompileRequest):
    """知识编译: 文档分块 → 实体/关系/事实抽取 → 页面生成/更新。

    同步 def(阻塞式 LLM 任务由线程池执行)。返回结构由 Java 持久化到 MySQL。
    """
    from app.wiki.compiler import compile_document

    settings = get_settings()
    llm = None
    if req.use_llm and settings.wiki_compile_llm:
        try:
            from app.llm.factory import get_llm_provider

            llm = get_llm_provider()
        except Exception as e:
            logger.warning("Wiki 编译 LLM 不可用, 使用纯规则模式: %s", str(e)[:120])
    try:
        result = compile_document(
            knowledge_base_id=req.knowledge_base_id,
            document_id=req.document_id,
            document_name=req.document_name,
            existing_pages=[p.model_dump(by_alias=True) for p in req.existing_pages],
            llm=llm,
            use_llm=llm is not None,
        )
        return {"code": 0, "message": "ok", "data": result.to_dict()}
    except Exception as e:
        logger.exception("Wiki 编译失败: doc=%s", req.document_id)
        raise HTTPException(status_code=500, detail=f"知识编译失败: {str(e)[:200]}")


@router.post("/wiki/index")
def wiki_index_page(req: WikiPageIndexRequest):
    """Wiki 页面向量索引维护(创建/更新后调用, 幂等)。"""
    from app.wiki.searcher import get_wiki_searcher

    get_wiki_searcher().index_page(
        req.knowledge_base_id, req.page_id, req.title, req.summary, req.content_md
    )
    return {"code": 0, "message": "ok", "data": None}


@router.post("/wiki/remove")
def wiki_remove_page(req: WikiPageRemoveRequest):
    """Wiki 页面索引删除(页面删除后调用)。"""
    from app.wiki.searcher import get_wiki_searcher

    get_wiki_searcher().remove_page(req.knowledge_base_id, req.page_id)
    return {"code": 0, "message": "ok", "data": None}


@router.post("/wiki/search")
def wiki_search(req: WikiSearchRequest):
    """Wiki 语义检索(调试/前端页面搜索)。"""
    from app.wiki.searcher import get_wiki_searcher

    hits = get_wiki_searcher().search(
        req.knowledge_base_ids, req.query, top_k=min(req.top_k, 10)
    )
    return {"code": 0, "message": "ok", "data": {"query": req.query, "hits": hits}}


# =====================================================================
# CYBERRAG X: Agentic RAG 研究工作流(SSE)
# =====================================================================
@router.post("/agent/research/stream")
def agent_research_stream(req: AgentResearchRequest):
    """Agent 研究工作流(SSE 流式)。

    事件格式(统一, 与任务书口径一致):
      data: {"task_id", "event_type": "task_start|node_start|node_done|node_error|
              delta|citation_warning|task_done|task_failed|task_cancelled",
             "node_name", "status", "timestamp", "duration_ms", "summary", "error", "data"}
    task_done 事件的 data.result 携带完整结果(答案/引用/Trace/计划/节点序列)。
    """
    from app.agent.orchestrator import AgentOrchestrator

    settings = get_settings()
    orchestrator = AgentOrchestrator(mode=req.mode)
    params = RagParams(wiki=req.wiki, graph=req.graph, top_k=5)
    history = [ChatHistoryItem(role=h.role, content=h.content) for h in req.history]

    def sse_gen():
        try:
            for event in orchestrator.run(
                req.task_id, req.question, req.knowledge_base_ids, params, history
            ):
                yield f"data: {json.dumps(event, ensure_ascii=False, default=str)}\n\n"
        except Exception as e:
            logger.exception("Agent SSE 流异常")
            yield f"data: {json.dumps({'task_id': req.task_id, 'event_type': 'task_failed', 'status': 'error', 'error': str(e)[:200]}, ensure_ascii=False)}\n\n"

    return StreamingResponse(
        sse_gen(),
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "X-Accel-Buffering": "no",
            "Connection": "keep-alive",
        },
    )
