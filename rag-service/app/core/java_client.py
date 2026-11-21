"""Java 后端内部 API 客户端: rag-service → Spring Boot(图谱子图 / Wiki 页面查询)。

通信受 X-Internal-Token 保护(与 Java→Python 方向共用令牌, 双向互信)。
所有方法失败时返回 None/空并由调用方降级(图/Wiki 增强是可选路径, 不阻塞主管线)。
"""
import logging
import threading

import httpx

from app.core.config import get_settings

logger = logging.getLogger("cyber-rag.java")

_TIMEOUT = 8.0  # 秒: 检索期图查询必须快进快出


class JavaInternalClient:
    """轻量内部客户端(进程级复用, 线程安全)。"""

    def __init__(self, base_url: str | None = None, token: str | None = None):
        settings = get_settings()
        self.base_url = (base_url or settings.java_internal_url).rstrip("/")
        self.token = token or settings.rag_internal_token
        self._client: httpx.Client | None = None
        self._lock = threading.Lock()

    @property
    def enabled(self) -> bool:
        return bool(self.base_url)

    def _get(self) -> httpx.Client:
        if self._client is None:
            with self._lock:
                if self._client is None:
                    self._client = httpx.Client(timeout=_TIMEOUT)
        return self._client

    def _headers(self) -> dict:
        h = {"Content-Type": "application/json"}
        if self.token:
            h["X-Internal-Token"] = self.token
        return h

    # ---------------------------------------------------------------- 图谱
    def graph_lookup(
        self,
        knowledge_base_ids: list[int],
        entities: list[str],
        depth: int = 1,
        max_nodes: int = 60,
    ) -> dict | None:
        """查询实体邻域子图。返回 {entities: [...], relations: [...], truncated} 或 None。

        entities: 归一化前的原始实体名(Java 侧做归一化匹配)。
        """
        if not self.enabled or not entities:
            return None
        try:
            resp = self._get().post(
                f"{self.base_url}/internal/graph/lookup",
                json={
                    "knowledgeBaseIds": knowledge_base_ids,
                    "entities": entities[:20],
                    "depth": min(depth, 2),
                    "maxNodes": max_nodes,
                },
                headers=self._headers(),
            )
            resp.raise_for_status()
            body = resp.json()
            data = body.get("data") if isinstance(body, dict) else None
            return data if isinstance(data, dict) else None
        except Exception as e:
            logger.warning("图谱查询失败(降级跳过): %s", str(e)[:120])
            return None

    # ---------------------------------------------------------------- Wiki
    def wiki_pages(self, page_ids: list[int]) -> list[dict]:
        """按 ID 批量取 Wiki 页面(引用核验/页面正文引用时使用)。"""
        if not self.enabled or not page_ids:
            return []
        try:
            resp = self._get().post(
                f"{self.base_url}/internal/wiki/pages",
                json={"pageIds": page_ids[:20]},
                headers=self._headers(),
            )
            resp.raise_for_status()
            body = resp.json()
            data = body.get("data") if isinstance(body, dict) else None
            return data.get("pages", []) if isinstance(data, dict) else []
        except Exception as e:
            logger.warning("Wiki 页面查询失败(降级跳过): %s", str(e)[:120])
            return []


_client: JavaInternalClient | None = None
_client_lock = threading.Lock()


def get_java_client() -> JavaInternalClient:
    global _client
    if _client is not None:
        return _client
    with _client_lock:
        if _client is None:
            _client = JavaInternalClient()
        return _client
