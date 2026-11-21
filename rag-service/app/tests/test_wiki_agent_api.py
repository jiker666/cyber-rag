"""CYBERRAG X API 集成测试: Wiki 编译/索引/检索 + Agent SSE 流(离线)。"""
import json

import pytest
from fastapi.testclient import TestClient

from app.main import app


@pytest.fixture()
def wiki_client(monkeypatch, fake_embedding, fake_llm, memory_store):
    """真实内存 Chroma + Fake LLM/Embedding 的 API 客户端。

    wiki 索引单例与编译器/检索器的向量库全部指向 memory_store, 保证同库读写。
    """
    import app.wiki.searcher as searcher_mod
    from app.wiki.searcher import WikiSearcher

    monkeypatch.setattr("app.api.routes.get_vector_store", lambda: memory_store)
    monkeypatch.setattr("app.api.ingest_service.get_embedding_provider", lambda: fake_embedding)
    monkeypatch.setattr("app.api.ingest_service.get_vector_store", lambda: memory_store)
    monkeypatch.setattr("app.wiki.compiler.get_vector_store", lambda: memory_store)
    monkeypatch.setattr("app.rag.retriever.get_vector_store", lambda: memory_store)
    monkeypatch.setattr(searcher_mod, "_searcher", WikiSearcher(store=memory_store))
    # 密封性: 禁用 CrossEncoder(防测试触发真实模型下载)
    from app.core.config import get_settings

    monkeypatch.setattr(get_settings(), "reranker_enabled", False, raising=False)

    with TestClient(app) as c:
        # 预置文档分块(证据层)
        resp = c.post(
            "/api/ingest/text",
            json={
                "knowledge_base_id": 1,
                "document_id": 11,
                "document_name": "SQL注入防护指南.md",
                "source": "SQL注入防护指南.md",
                "text": (
                    "SQL注入是将恶意SQL语句插入查询参数的攻击技术, 攻击者可借此读取或篡改数据。"
                    "防御SQL注入应使用参数化查询和预编译语句, 并对输入做白名单校验。"
                    "最小权限原则可显著降低SQL注入的危害范围, 数据库账号不应使用root。"
                ) * 4,
                "chunk_size": 120,
                "chunk_overlap": 20,
            },
        )
        assert resp.status_code == 200
        yield c


def _sse_events(text: str) -> list[dict]:
    events = []
    for block in text.strip().split("\n\n"):
        for line in block.splitlines():
            if line.startswith("data: "):
                events.append(json.loads(line[len("data: "):]))
    return events


class TestWikiEndpoints:
    def test_compile_rule_mode_returns_pages_and_graph(self, wiki_client):
        resp = wiki_client.post("/api/wiki/compile", json={
            "knowledge_base_id": 1, "document_id": 11,
            "document_name": "SQL注入防护指南.md", "use_llm": False,
        })
        assert resp.status_code == 200
        data = resp.json()["data"]
        assert data["chunkCount"] >= 1
        assert data["llmUsed"] is False
        assert data["pages"] and data["pages"][0]["op"] == "create"
        assert data["pages"][0]["status"] == "NEEDS_REVIEW"  # 规则模板需人工审核
        assert data["entities"] and data["relations"]
        assert all(r["evidenceText"] for r in data["relations"])

    def test_index_search_remove_roundtrip(self, wiki_client):
        # 索引页面 → 检索命中 → 删除 → 检索为空
        resp = wiki_client.post("/api/wiki/index", json={
            "knowledge_base_id": 1, "page_id": 101, "title": "sql注入",
            "summary": "注入攻击与防御", "content_md": "# sql注入\n参数化查询与预编译语句。",
        })
        assert resp.status_code == 200
        resp = wiki_client.post("/api/wiki/search", json={
            "knowledge_base_ids": [1], "query": "参数化查询与预编译语句如何防御sql注入", "top_k": 5,
        })
        hits = resp.json()["data"]["hits"]
        assert hits and hits[0]["pageId"] == 101
        assert hits[0]["score"] > 0
        resp = wiki_client.post("/api/wiki/remove", json={
            "knowledge_base_id": 1, "page_id": 101,
        })
        assert resp.status_code == 200
        resp = wiki_client.post("/api/wiki/search", json={
            "knowledge_base_ids": [1], "query": "参数化查询与预编译语句如何防御sql注入", "top_k": 5,
        })
        assert resp.json()["data"]["hits"] == []

    def test_search_rejects_empty_kb_list(self, wiki_client):
        resp = wiki_client.post("/api/wiki/search", json={
            "knowledge_base_ids": [], "query": "任意", "top_k": 5,
        })
        assert resp.status_code == 422  # 至少一个知识库是接口契约

    def test_compile_missing_document_returns_empty(self, wiki_client):
        resp = wiki_client.post("/api/wiki/compile", json={
            "knowledge_base_id": 1, "document_id": 999,
            "document_name": "不存在.md", "use_llm": False,
        })
        assert resp.status_code == 200
        assert resp.json()["data"]["pages"] == []


class TestAgentStreamEndpoint:
    def test_sse_stream_full_lifecycle(self, wiki_client):
        resp = wiki_client.post("/api/agent/research/stream", json={
            "taskId": "task-0001", "question": "什么是SQL注入",
            "knowledgeBaseIds": [1], "mode": "agentic",
        })
        assert resp.status_code == 200
        assert resp.headers["content-type"].startswith("text/event-stream")
        events = _sse_events(resp.text)
        types = [e["event_type"] for e in events]
        assert types[0] == "task_start"
        assert types[-1] == "task_done"
        assert "node_done" in types and "delta" in types
        # 统一事件格式契约
        for e in events:
            assert e["task_id"] == "task-0001"
            assert e["timestamp"] and "summary" in e and "error" in e
        result = events[-1]["data"]["result"]
        assert result["answer"]
        assert result["sources"] and result["nodesExecuted"]
        assert result["route"]["route"] == "AGENT_FAST"  # 简单问题快速路径
        assert result["citationReport"]

    def test_sse_stream_validation_error(self, wiki_client):
        resp = wiki_client.post("/api/agent/research/stream", json={
            "taskId": "task-0002", "question": "", "knowledgeBaseIds": [1],
        })
        assert resp.status_code == 422
