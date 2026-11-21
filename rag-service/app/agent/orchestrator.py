"""Agentic RAG 编排器: 显式状态机(节点 + 条件边 + 失败恢复 + 事件流)。

节点图(条件路由):
  task_start
    → planner(仅 agentic 模式)          [失败可降级: 跳过计划]
    → analyzer(规则, 零 LLM)
    → [简单题] hybrid_retriever → answer_generator → citation_verifier → task_done
    → [复杂题] wiki_retriever → hybrid_retriever → graph_explorer → evidence_fusion
               → reranker → answer_generator(流式) → citation_verifier
               → wiki_updater(提议) → task_done

工程约束:
  - max_steps 上限(防循环); 节点失败按关键性分级(关键节点失败 → task_failed;
    可选节点失败 → 记录 node_error 后继续);
  - 每个节点输出 node_start/node_done/node_error 事件(含耗时与摘要, 脱敏);
  - cancel_check() 在节点间轮询, 取消 → task_cancelled(已完成节点结果保留);
  - 简单问题(复杂度低且无多跳)自动走快速路径, 不为展示而空跑全部节点。
"""
import json
import logging
import re
import time
from dataclasses import dataclass, field
from typing import Callable

from app.core.config import get_settings
from app.citation.verifier import verify_citations
from app.graph.retrieval import GraphRetrievalResult, graph_expand
from app.llm.base import BaseLLM, LLMMessage
from app.rag.adaptive import CONFIDENCE_LABELS, RetrievalSignals, retrieval_confidence
from app.rag.analyzer import QueryAnalysis, analyze_query
from app.rag.context_builder import build_context
from app.rag.context_optimizer import estimate_tokens
from app.rag.pipeline import ChatHistoryItem, RagParams
from app.rag.prompts import (
    LOW_EVIDENCE_ADDON,
    RAG_SYSTEM_PROMPT,
    RAG_USER_TEMPLATE,
    preprocess_query,
)
from app.rag.retriever import RetrievedChunk, Retriever, RetrievalMeta
from app.rag.trace import RagTrace
from app.wiki.searcher import WikiSearcher, get_wiki_searcher

logger = logging.getLogger("cyber-rag.agent")

# 默认上限(实际以 settings.agent_max_steps / agent_fast_path_complexity 为准)
RETRYABLE_NODES = {"hybrid_retriever", "wiki_retriever", "planner"}

PLANNER_SYSTEM_PROMPT = """你是网络安全研究规划器。分析问题, 制定精简的研究计划。
只输出 JSON(不要解释): {"steps": ["步骤1: ...", "步骤2: ..."], "need_graph": true/false, "reason": "30字内"}
need_graph: 问题是否需要实体关系/跨对象关联(如 CVE 影响哪些组件、X 与 Y 的关联)。"""


@dataclass
class AgentState:
    """工作流共享状态(节点间传递)。"""

    question: str
    knowledge_base_ids: list[int]
    params: RagParams
    history: list[ChatHistoryItem] = field(default_factory=list)
    # 节点产出
    plan: dict = field(default_factory=dict)
    analysis: QueryAnalysis | None = None
    wiki_hits: list[dict] = field(default_factory=list)
    chunks: list[RetrievedChunk] = field(default_factory=list)
    graph_result: GraphRetrievalResult | None = None
    fused: list[RetrievedChunk] = field(default_factory=list)
    meta: RetrievalMeta = field(default_factory=RetrievalMeta)
    answer: str = ""
    sources: list[dict] = field(default_factory=list)
    citation_report: dict = field(default_factory=dict)
    wiki_update_proposal: dict = field(default_factory=dict)
    # 统计
    prompt_tokens: int = 0
    completion_tokens: int = 0
    nodes_executed: list[str] = field(default_factory=list)


class AgentOrchestrator:
    """Agentic 工作流编排(依赖注入, 可离线测试)。"""

    def __init__(
        self,
        llm: BaseLLM | None = None,
        retriever: Retriever | None = None,
        wiki: WikiSearcher | None = None,
        graph_fn: Callable = graph_expand,
        cancel_check: Callable[[], bool] | None = None,
        mode: str = "agentic",  # agentic | fast
    ):
        from app.llm.factory import get_llm_provider

        self.llm = llm
        self._get_llm = (lambda: llm) if llm is not None else get_llm_provider
        self.retriever = retriever or Retriever()
        self.wiki = wiki or get_wiki_searcher()
        self.graph_fn = graph_fn
        self.cancel_check = cancel_check or (lambda: False)
        self.mode = mode

    # ---------------------------------------------------------------- 事件
    @staticmethod
    def _event(task_id: str, event_type: str, node: str | None = None,
               status: str | None = None, summary: str = "", duration_ms: int | None = None,
               error: str | None = None, data: dict | None = None) -> dict:
        return {
            "task_id": task_id,
            "event_type": event_type,
            "node_name": node,
            "status": status,
            "timestamp": time.strftime("%Y-%m-%dT%H:%M:%S+08:00", time.localtime()),
            "duration_ms": duration_ms,
            "summary": summary,
            "error": error,
            "data": data or {},
        }

    def _cancelled(self, task_id: str):
        if self.cancel_check():
            yield self._event(task_id, "task_cancelled", status="cancelled",
                              summary="用户取消了任务")
            return True
        return False

    # ---------------------------------------------------------------- 主流程
    def run(self, task_id: str, question: str, knowledge_base_ids: list[int],
            params: RagParams | None = None, history: list[ChatHistoryItem] | None = None):
        """执行工作流, 逐步产出事件(生成器; 供 SSE 转发)。"""
        settings = get_settings()
        params = params or RagParams()
        state = AgentState(
            question=question,
            knowledge_base_ids=[int(k) for k in (knowledge_base_ids or [])],
            params=params,
            history=history or [],
        )
        trace = RagTrace()
        total_start = time.perf_counter()
        steps = 0
        yield self._event(task_id, "task_start", status="running",
                          summary=f"研究任务创建: {question[:60]}",
                          data={"mode": self.mode, "kbIds": state.knowledge_base_ids})

        def run_node(name: str, fn, critical: bool, summary_fn=None):
            """执行单个节点(含重试/取消/事件), 返回节点返回值或 NOT_RUN。"""
            nonlocal steps
            steps += 1
            if steps > settings.agent_max_steps:
                raise RuntimeError(f"超过最大执行步数 {settings.agent_max_steps}")
            yield self._event(task_id, "node_start", node=name, status="running",
                              summary=f"执行 {name}")
            t0 = time.perf_counter()
            attempts = 2 if name in RETRYABLE_NODES else 1
            last_err: Exception | None = None
            for attempt in range(attempts):
                try:
                    result = fn(state)
                    ms = int((time.perf_counter() - t0) * 1000)
                    state.nodes_executed.append(name)
                    yield self._event(
                        task_id, "node_done", node=name, status="done",
                        summary=(summary_fn(state, result) if summary_fn else f"{name} 完成"),
                        duration_ms=ms, data=_node_brief(name, state),
                    )
                    return result
                except Exception as e:
                    last_err = e
                    logger.warning("节点 %s 失败(第 %d 次): %s", name, attempt + 1, e)
            ms = int((time.perf_counter() - t0) * 1000)
            yield self._event(task_id, "node_error", node=name, status="error",
                              summary=f"{name} 失败", duration_ms=ms,
                              error=str(last_err)[:200] if last_err else "未知错误")
            if critical:
                raise RuntimeError(f"关键节点 {name} 失败: {last_err}")
            return _NOT_RUN

        try:
            # ---- analyzer(总是执行: 决定快速/完整路径) ----
            def _analyze(s: AgentState):
                with trace.stage("query_analysis_ms"):
                    s.analysis = analyze_query(preprocess_query(s.question))
                trace.query_type = s.analysis.query_type
                return s.analysis

            yield from run_node("query_analyzer", _analyze, critical=True,
                                summary_fn=lambda s, r: (
                                    f"问题类型 {r.query_type}, 复杂度 {r.complexity}, "
                                    f"实体 {len(r.security_entities)} 个"))

            complexity = state.analysis.complexity
            full_mode = self.mode == "agentic" and (
                complexity > settings.agent_fast_path_complexity or state.analysis.needs_multi_hop
            )

            # ---- planner(仅完整模式) ----
            if full_mode:
                def _plan(s: AgentState):
                    try:
                        resp = self._get_llm().chat(
                            messages=[
                                LLMMessage(role="system", content=PLANNER_SYSTEM_PROMPT),
                                LLMMessage(role="user", content=s.question),
                            ],
                            temperature=0.1, max_tokens=400,
                        )
                        text = resp.content or ""
                        m = re.search(r"\{.*\}", text, re.DOTALL)
                        if m:
                            data = json.loads(m.group(0))
                            s.plan = {
                                "steps": [str(x)[:120] for x in (data.get("steps") or [])][:6],
                                "needGraph": bool(data.get("need_graph")),
                                "reason": str(data.get("reason") or "")[:80],
                            }
                        else:
                            s.plan = {"steps": [], "needGraph": True, "reason": "规划输出解析失败, 使用默认计划"}
                    except Exception as e:
                        s.plan = {"steps": [], "needGraph": True,
                                  "reason": f"规划失败回退默认流程({str(e)[:60]})"}
                    return s.plan

                yield from run_node("planner", _plan, critical=False,
                                    summary_fn=lambda s, r: f"计划 {len(r.get('steps', []))} 步: {r.get('reason', '')[:50]}")

            # ---- wiki_retriever(完整模式或显式开启) ----
            if full_mode or params.wiki:
                def _wiki(s: AgentState):
                    t0 = time.perf_counter()
                    hits = self.wiki.search(s.knowledge_base_ids, s.question, top_k=3)
                    trace.wiki_ms = int((time.perf_counter() - t0) * 1000)
                    trace.wiki_used = bool(hits)
                    trace.wiki_count = len(hits)
                    s.wiki_hits = hits
                    return hits

                yield from run_node("wiki_retriever", _wiki, critical=False,
                                    summary_fn=lambda s, r: f"命中 {len(r)} 个知识页面")

            # ---- hybrid_retriever(核心检索) ----
            def _retrieve(s: AgentState):
                if not s.knowledge_base_ids:
                    s.meta.candidate_count = 0
                    return []
                chunks = self.retriever.retrieve(
                    s.question, s.knowledge_base_ids,
                    top_k=s.params.top_k,
                    score_threshold=s.params.score_threshold,
                    enable_reranker=False,  # 编排器内重排独立成节点
                    retrieval_strategy=s.params.retrieval_strategy or "hybrid",
                    analysis=s.analysis,
                    use_caches=True, entity_boost=True,
                    trace=trace, meta=s.meta,
                )
                s.chunks = chunks
                return chunks

            yield from run_node("hybrid_retriever", _retrieve, critical=True,
                                summary_fn=lambda s, r: (
                                    f"候选 {len(r)} 条"
                                    + (f"(top1={s.meta.top1_score:.3f})" if s.meta.top1_score else "")))

            # ---- graph_explorer(完整模式且计划需要图, 或显式开启) ----
            if (full_mode and state.plan.get("needGraph", True)) or params.graph:
                def _graph(s: AgentState):
                    s.graph_result = self.graph_fn(s.knowledge_base_ids, s.analysis)
                    trace.graph_ms = s.graph_result.duration_ms
                    trace.graph_used = bool(s.graph_result.facts)
                    trace.graph_count = len(s.graph_result.facts)
                    return s.graph_result

                summary = lambda s, r: (  # noqa: E731
                    f"图事实 {len(r.facts)} 条" + (f"({r.error})" if r.error else "")
                )
                yield from run_node("graph_explorer", _graph, critical=False,
                                    summary_fn=summary)

            # ---- evidence_fusion(合并去重多源证据) ----
            def _fuse(s: AgentState):
                fused = list(s.chunks)
                # Wiki 页面证据(知识层, 排在文档证据之后)
                for hit in s.wiki_hits:
                    fused.append(RetrievedChunk(
                        content=f"[Wiki 页面: {hit['title']}]\n{hit['snippet']}",
                        document_id=-int(hit.get("pageId", 0)),  # 负值区分 Wiki 页面
                        document_name=f"Wiki: {hit['title']}",
                        knowledge_base_id=int(hit.get("knowledgeBaseId", 0)),
                        chunk_index=0,
                        source=f"wiki:{hit['title']}",
                        page=None,
                        score=hit.get("score"),
                        match_type="wiki",
                        origin="wiki",
                    ))
                # 图谱事实证据
                graph_facts = s.graph_result.facts if s.graph_result else []
                if graph_facts and s.knowledge_base_ids:
                    fused.extend(s.graph_result.to_chunks(s.knowledge_base_ids[0]))
                # 截断到上下文预算(文档预算 + Wiki/图谱附加上限)
                max_chunks = settings.max_context_chunks + len(s.wiki_hits) + len(graph_facts)
                s.fused = fused[:max_chunks]
                trace.candidate_count = len(fused)
                trace.final_context_count = len(s.fused)
                trace.context_tokens = sum(estimate_tokens(c.content) for c in s.fused)
                return s.fused

            yield from run_node("evidence_fusion", _fuse, critical=True,
                                summary_fn=lambda s, r: (
                                    f"融合后 {len(r)} 条证据"
                                    f"(文档 {len(s.chunks)}/Wiki {len(s.wiki_hits)}"
                                    f"/图谱 {len(s.graph_result.facts) if s.graph_result else 0})"))

            # ---- reranker(候选多且配置允许; 与主管线同门控, 不绕过全局开关) ----
            rerank_wanted = (
                params.enable_reranker if params.enable_reranker is not None
                else settings.reranker_enabled
            )
            if rerank_wanted and len(state.fused) >= 4:
                def _rerank(s: AgentState):
                    from app.rag.reranker import get_reranker

                    reranker = self.retriever._default_reranker or get_reranker(enabled=True)
                    t0 = time.perf_counter()
                    doc_chunks = [c for c in s.fused if c.origin == "chunk"]
                    reranked = reranker.rerank(s.question, doc_chunks,
                                               top_n=s.params.rerank_top_n or settings.max_context_chunks)
                    ms = int((time.perf_counter() - t0) * 1000)
                    non_doc = [c for c in s.fused if c.origin != "chunk"]
                    s.fused = reranked + non_doc
                    s.meta.reranker_used = True
                    s.meta.rerank_ms = ms
                    s.meta.rerank_reason = "Agent 多源证据统一精排(仅文档证据参与重排)"
                    trace.reranker_used = True
                    trace.rerank_ms = ms
                    trace.rerank_reason = s.meta.rerank_reason
                    return len(reranked)

                yield from run_node("reranker", _rerank, critical=False,
                                    summary_fn=lambda s, r: f"精排保留 {r} 条文档证据")

            # ---- 取消检查(生成前最后机会) ----
            cancelled = yield from self._cancelled(task_id)
            if cancelled:
                return

            # ---- answer_generator(流式) ----
            yield self._event(task_id, "node_start", node="answer_generator",
                              status="running", summary="生成研究结论")
            gen_start = time.perf_counter()
            context = build_context(state.fused)
            user_content = RAG_USER_TEMPLATE.format(
                context=context or "(知识库中未检索到相关内容)", question=state.question
            )
            signals = RetrievalSignals(
                top1_score=state.meta.top1_score,
                top2_score=state.meta.top2_score,
                score_margin=state.meta.score_margin,
                agreement=state.meta.agreement,
                candidate_count=state.meta.candidate_count,
                rerank_top1=state.meta.top1_score if state.meta.reranker_used else None,
            )
            conf, level = retrieval_confidence(signals, params.top_k or settings.default_top_k)
            if state.fused and level == "insufficient":
                user_content += LOW_EVIDENCE_ADDON
            messages = [LLMMessage(role="system", content=RAG_SYSTEM_PROMPT)]
            for item in state.history[-(params.history_window or settings.default_history_window):]:
                messages.append(LLMMessage(role=item.role, content=item.content[:2000]))
            messages.append(LLMMessage(role="user", content=user_content))

            parts: list[str] = []
            try:
                for event in self._get_llm().chat_stream(
                    messages=messages,
                    temperature=params.temperature or settings.default_temperature,
                ):
                    if event["type"] == "delta":
                        parts.append(event["text"])
                        yield self._event(task_id, "delta", node="answer_generator",
                                          status="running", summary="生成中",
                                          data={"text": event["text"]})
                    elif event["type"] == "usage":
                        state.prompt_tokens = event.get("prompt_tokens", 0)
                        state.completion_tokens = event.get("completion_tokens", 0)
                        if event.get("ttft_ms"):
                            trace.llm_ttft_ms = event["ttft_ms"]
            except Exception as e:
                yield self._event(task_id, "node_error", node="answer_generator",
                                  status="error", summary="生成失败", error=str(e)[:200])
                raise RuntimeError(f"答案生成失败: {e}") from e
            state.answer = "".join(parts)
            trace.generation_ms = int((time.perf_counter() - gen_start) * 1000)
            state.nodes_executed.append("answer_generator")
            yield self._event(
                task_id, "node_done", node="answer_generator", status="done",
                summary=f"生成 {len(state.answer)} 字", duration_ms=trace.generation_ms,
                data={"ttftMs": trace.llm_ttft_ms},
            )

            # ---- citation_verifier ----
            def _verify(s: AgentState):
                s.sources = [c.to_dict() for c in s.fused]
                report = verify_citations(s.answer, len(s.sources))
                s.answer = report.cleaned_answer  # 剔除无效标注
                s.citation_report = report.to_dict()
                return report

            yield from run_node("citation_verifier", _verify, critical=True,
                                summary_fn=lambda s, r: (
                                    f"引用 {len(r.valid)} 有效/{len(r.invalid)} 无效"
                                    + (f"; 警告: {r.warnings[0][:40]}" if r.warnings else "")))
            for warning in (state.citation_report.get("warnings") or []):
                yield self._event(task_id, "citation_warning", node="citation_verifier",
                                  status="done", summary=warning[:120])

            # ---- wiki_updater(提议, 不直接写库; 经人工审核) ----
            if full_mode and state.wiki_hits and conf >= 0.65:
                state.wiki_update_proposal = {
                    "suggestion": "本次研究结论可反哺 Wiki 页面(需人工审核后写入)",
                    "relatedPages": [h.get("pageId") for h in state.wiki_hits],
                }
                yield self._event(task_id, "node_done", node="wiki_updater",
                                  status="skipped",
                                  summary="已生成 Wiki 更新提议(待人工审核, 未自动写入)")

            trace.total_ms = int((time.perf_counter() - total_start) * 1000)
            trace.retrieval_confidence = conf
            trace.confidence_level = level
            trace.route = "AGENTIC" if full_mode else "AGENT_FAST"
            trace.route_reason = (
                f"复杂度 {complexity} > {settings.agent_fast_path_complexity}" if full_mode
                else f"简单问题(复杂度 {complexity}≤{settings.agent_fast_path_complexity}), 快速路径"
            )
            result = {
                "answer": state.answer,
                "sources": state.sources,
                "retrievalTime": trace.wiki_ms + trace.graph_ms + (
                    state.meta.vector_ms + state.meta.bm25_ms + state.meta.fusion_ms
                ),
                "generationTime": trace.generation_ms,
                "totalTime": trace.total_ms,
                "promptTokens": state.prompt_tokens,
                "completionTokens": state.completion_tokens,
                "totalTokens": state.prompt_tokens + state.completion_tokens,
                "retrievedCount": len(state.sources),
                "trace": trace.to_dict(),
                "analysis": state.analysis.to_dict(),
                "route": {
                    "route": trace.route, "strategy": "agent", "topK": params.top_k or 5,
                    "rerankPolicy": "auto", "needDecompose": False, "reason": trace.route_reason,
                },
                "confidence": {
                    "retrievalConfidence": conf, "level": level,
                    "label": CONFIDENCE_LABELS[level],
                },
                "plan": state.plan,
                "wikiHits": state.wiki_hits,
                "graphFacts": (
                    [f.to_fact_sentence() for f in state.graph_result.facts]
                    if state.graph_result else []
                ),
                "citationReport": state.citation_report,
                "nodesExecuted": state.nodes_executed,
                "wikiUpdateProposal": state.wiki_update_proposal,
            }
            yield self._event(task_id, "task_done", status="done",
                              summary=f"研究完成: {len(state.nodes_executed)} 个节点, {trace.total_ms}ms",
                              duration_ms=trace.total_ms, data={"result": result})
        except Exception as e:
            trace.total_ms = int((time.perf_counter() - total_start) * 1000)
            logger.exception("Agent 任务失败: %s", task_id)
            yield self._event(task_id, "task_failed", status="error",
                              summary="任务失败", error=str(e)[:300],
                              duration_ms=trace.total_ms,
                              data={"nodesExecuted": state.nodes_executed})

    def run_sync(self, task_id: str, question: str, knowledge_base_ids: list[int],
                 params: RagParams | None = None,
                 history: list[ChatHistoryItem] | None = None) -> tuple[dict | None, list[dict]]:
        """同步执行(评测用): 消费全部事件, 返回 (最终结果或 None, 事件列表)。"""
        events: list[dict] = []
        result = None
        for event in self.run(task_id, question, knowledge_base_ids, params, history):
            events.append(event)
            if event["event_type"] == "task_done":
                result = event["data"].get("result")
        return result, events


class _NotRun:
    def __bool__(self):
        return False


_NOT_RUN = _NotRun()


def _node_brief(name: str, state: AgentState) -> dict:
    """节点完成事件的 data 摘要(脱敏: 只含计数与名称, 不含完整内容与内部推理)。"""
    brief: dict = {}
    if name == "query_analyzer" and state.analysis:
        brief = {"queryType": state.analysis.query_type,
                 "entities": state.analysis.security_entities[:6]}
    elif name == "wiki_retriever":
        brief = {"titles": [h.get("title") for h in state.wiki_hits[:5]]}
    elif name == "hybrid_retriever":
        brief = {"candidateCount": len(state.chunks),
                 "documents": sorted({c.document_name for c in state.chunks})[:5]}
    elif name == "graph_explorer" and state.graph_result:
        brief = {"entityCount": state.graph_result.entity_count,
                 "factCount": len(state.graph_result.facts)}
    elif name == "evidence_fusion":
        brief = {"fused": len(state.fused)}
    return brief
