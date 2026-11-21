"""Wiki 语义检索: Wiki 页面的向量索引(Chroma wiki_{kb} 集合)与查询。

页面持久化在 MySQL(Java), 向量索引由 rag-service 维护:
  - 页面创建/更新 → index_page(重建该页向量)
  - 页面删除     → remove_page
  - RAG 检索期   → search(与文档候选融合)
索引内容 = 标题 + 摘要 + 正文前 N 字符(控制向量体积), metadata 携带 page_id 供回溯。
"""
import logging
import re
import threading

from app.embedding.factory import get_embedding_provider
from app.vectorstore.chroma_store import ChromaStore, get_vector_store

logger = logging.getLogger("cyber-rag.wiki.searcher")

# 索引文本上限(字符): 摘要+正文节选, 避免长页面拖慢向量化
INDEX_TEXT_LIMIT = 1800
WIKI_SEARCH_TOP_K = 3
WIKI_SCORE_THRESHOLD = 0.45


def wiki_collection_name(knowledge_base_id: int) -> str:
    return f"wiki_{int(knowledge_base_id)}"


def build_index_text(title: str, summary: str, content_md: str) -> str:
    """页面 → 索引文本: 标题加权重复 + 摘要 + 正文(去 Markdown 标记)。"""
    plain = re.sub(r"[#*`>\-\|\[\]]+", " ", content_md or "")
    plain = re.sub(r"\s+", " ", plain).strip()
    parts = [title, title, summary or "", plain[:INDEX_TEXT_LIMIT]]
    return "\n".join(p for p in parts if p)


class WikiSearcher:
    """Wiki 页面向量检索(依赖注入 store 便于测试)。"""

    def __init__(self, store: ChromaStore | None = None):
        self.store = store or get_vector_store()
        self._lock = threading.Lock()

    # ------------------------------------------------------------ 索引维护
    def index_page(self, knowledge_base_id: int, page_id: int,
                   title: str, summary: str, content_md: str) -> None:
        """新建/更新页面索引(先删旧记录再写入, 幂等)。"""
        text = build_index_text(title, summary, content_md)
        if not text.strip():
            return
        collection = wiki_collection_name(knowledge_base_id)
        with self._lock:
            self.store.delete_where(collection, {"page_id": int(page_id)})
        vector = get_embedding_provider().embed_query(text)
        col = self.store.client.get_or_create_collection(
            name=collection, metadata={"hnsw:space": "cosine"}
        )
        with self._lock:
            col.add(
                ids=[f"page_{page_id}"],
                embeddings=[vector],
                documents=[text],
                metadatas=[{
                    "page_id": int(page_id),
                    "knowledge_base_id": int(knowledge_base_id),
                    "title": title,
                    "page_type": "wiki",
                }],
            )
        logger.info("Wiki 索引更新: kb=%s page=%s", knowledge_base_id, page_id)

    def remove_page(self, knowledge_base_id: int, page_id: int) -> None:
        with self._lock:
            self.store.delete_where(
                wiki_collection_name(knowledge_base_id), {"page_id": int(page_id)}
            )

    def remove_kb(self, knowledge_base_id: int) -> None:
        name = wiki_collection_name(knowledge_base_id)
        try:
            self.store.client.delete_collection(name)
        except Exception:
            pass

    # ------------------------------------------------------------ 检索
    def search(self, knowledge_base_ids: list[int], query: str,
               top_k: int = WIKI_SEARCH_TOP_K,
               score_threshold: float = WIKI_SCORE_THRESHOLD) -> list[dict]:
        """多知识库 Wiki 页面检索, 返回按相似度排序的 [{pageId, title, snippet, score, kbId}]。"""
        if not knowledge_base_ids or not query.strip():
            return []
        vector = get_embedding_provider().embed_query(query)
        hits: list[dict] = []
        for kb_id in knowledge_base_ids:
            try:
                collection = wiki_collection_name(kb_id)
                col = self.store.client.get_or_create_collection(
                    name=collection, metadata={"hnsw:space": "cosine"}
                )
                if col.count() == 0:
                    continue
                result = col.query(
                    query_embeddings=[vector],
                    n_results=min(top_k, col.count()),
                    include=["documents", "metadatas", "distances"],
                )
                docs = (result.get("documents") or [[]])[0]
                metas = (result.get("metadatas") or [[]])[0]
                dists = (result.get("distances") or [[]])[0]
                for doc, meta, dist in zip(docs, metas, dists):
                    score = round(1.0 - float(dist), 4)
                    if score < score_threshold:
                        continue
                    hits.append({
                        "pageId": int((meta or {}).get("page_id", 0)),
                        "title": str((meta or {}).get("title", "")),
                        "knowledgeBaseId": int(kb_id),
                        "snippet": str(doc)[:320],
                        "score": score,
                    })
            except Exception as e:
                logger.warning("Wiki 检索失败(kb=%s): %s, 跳过", kb_id, e)
        hits.sort(key=lambda h: h["score"], reverse=True)
        return hits[:top_k]


_searcher: WikiSearcher | None = None
_searcher_lock = threading.Lock()


def get_wiki_searcher() -> WikiSearcher:
    global _searcher
    if _searcher is not None:
        return _searcher
    with _searcher_lock:
        if _searcher is None:
            _searcher = WikiSearcher()
        return _searcher
