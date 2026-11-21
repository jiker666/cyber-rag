"""CYBERRAG X Agent 编排器测试: 快速/完整路径、失败分级、取消、引用核验、事件格式。

全部离线: Retriever / WikiSearcher / 图扩展 / LLM 均为注入的替身。
"""
import pytest

from app.agent.orchestrator import AgentOrchestrator
from app.graph.retrieval import GraphEvidence, GraphRetrievalResult
from app.rag.pipeline import RagParams
from app.rag.retriever import RetrievedChunk


# ---------------------------------------------------------------- 替身

def _chunk(name: str, idx: int = 0) -> RetrievedChunk:
    return RetrievedChunk(
        content=f"{name} 的文档证据内容: 参数化查询可防御注入攻击。",
        document_id=10 + idx, document_name=f"{name}.md",
        knowledge_base_id=1, chunk_index=idx, source=f"{name}.md",
        page=1, score=0.82, match_type="both",
    )


class FakeRetriever:
    """返回固定文档候选; fail=True 模拟检索层故障(测试重试与关键性分级)。"""

    def __init__(self, chunks=None, fail=False):
        self.chunks = chunks or [_chunk("SQL注入防护", 0), _chunk("注入防御清单", 1)]
        self.fail = fail
        self.call_count = 0
        self._default_reranker = _PassthroughReranker()

    def retrieve(self, question, kb_ids, **kwargs):
        self.call_count += 1
        if self.fail:
            raise RuntimeError("向量库不可用")
        return list(self.chunks)


class _PassthroughReranker:
    name = "fake-reranker"

    def rerank(self, question, chunks, top_n=None):
        return list(chunks[: top_n or len(chunks)])


class FakeWiki:
    def __init__(self, hits=None):
        self.hits = hits or []

    def search(self, kb_ids, query, top_k=3):
        return list(self.hits[:top_k])


def _graph_fn(facts=None, fail=False):
    def fn(kb_ids, analysis):
        if fail:
            raise RuntimeError("图服务超时")
        return GraphRetrievalResult(
            facts=facts or [], entity_count=0, relation_count=len(facts or []),
        )
    return fn


class FakeAgentLLM:
    """planner(chat) + 生成(chat_stream) 双通道假 LLM。"""

    name = "agent-fake"
    model = "agent-fake"

    def __init__(self, planner_json=None, answer="[1] 综合证据的回答。"):
        self.planner_json = planner_json or (
            '{"steps": ["步骤1: 检索漏洞详情", "步骤2: 关联受影响组件"], '
            '"need_graph": true, "reason": "需要跨对象关联"}'
        )
        self.answer = answer

    def chat(self, messages, temperature=0.3, max_tokens=None):
        from app.llm.base import LLMResult

        return LLMResult(content=self.planner_json, prompt_tokens=10,
                         completion_tokens=10, total_tokens=20)

    def chat_stream(self, messages, temperature=0.3):
        for piece in (self.answer[: self.answer.find(" ") + 1] or self.answer[:4],
                      self.answer[self.answer.find(" ") + 1:] if " " in self.answer else ""):
            if piece:
                yield {"type": "delta", "text": piece}
        yield {"type": "usage", "prompt_tokens": 120, "completion_tokens": 30,
               "ttft_ms": 12}


def _run(orchestrator, question, params=None):
    events = list(orchestrator.run("task-1", question, [1], params or RagParams()))
    done = [e for e in events if e["event_type"] == "task_done"]
    return events, (done[0]["data"]["result"] if done else None)


def _make(llm=None, retriever=None, wiki=None, graph=None, cancel=None, mode="agentic"):
    return AgentOrchestrator(
        llm=llm or FakeAgentLLM(),
        retriever=retriever or FakeRetriever(),
        wiki=wiki or FakeWiki(),
        graph_fn=graph if graph is not None else _graph_fn(),
        cancel_check=cancel or (lambda: False),
        mode=mode,
    )


# ---------------------------------------------------------------- 路径选择

class TestPathSelection:
    def test_simple_question_takes_fast_path(self):
        orch = _make()
        events, result = _run(orch, "什么是SQL注入")
        nodes = result["nodesExecuted"]
        assert "query_analyzer" in nodes
        assert "hybrid_retriever" in nodes
        assert "evidence_fusion" in nodes
        assert "answer_generator" in nodes
        assert "citation_verifier" in nodes
        # 快速路径不为展示空跑节点
        assert "planner" not in nodes
        assert "wiki_retriever" not in nodes
        assert "graph_explorer" not in nodes
        assert result["route"]["route"] == "AGENT_FAST"
        assert "快速路径" in result["route"]["reason"]
        # 全局重排关闭时(默认配置)不加载 CrossEncoder, 不执行精排节点
        assert "reranker" not in nodes

    def test_complex_question_takes_full_path(self):
        wiki = FakeWiki(hits=[{"pageId": 5, "title": "CVE-2021-44228",
                               "knowledgeBaseId": 1, "snippet": "Log4Shell 页面摘要",
                               "score": 0.71}])
        graph = _graph_fn(facts=[GraphEvidence(
            source_name="CVE-2021-44228", source_type="CVE",
            target_name="log4j", target_type="PRODUCT",
            relation_type="AFFECTS_PRODUCT",
            evidence_text="Log4Shell 影响 log4j-core。",
            confidence=0.9, document_id=11)])
        orch = _make(wiki=wiki, graph=graph)
        events, result = _run(orch, "CVE-2021-44228 影响哪些组件, 与JNDI注入有什么关系, 该如何防御?",
                              RagParams(enable_reranker=True))
        nodes = result["nodesExecuted"]
        for expected in ("planner", "wiki_retriever", "hybrid_retriever",
                         "graph_explorer", "evidence_fusion", "reranker",
                         "answer_generator", "citation_verifier"):
            assert expected in nodes, f"缺少节点 {expected}"
        assert result["route"]["route"] == "AGENTIC"
        assert result["plan"]["steps"] and result["plan"]["needGraph"] is True
        # 多源证据融合: 文档 + Wiki + 图谱, origin 区分来源层
        origins = {s["origin"] for s in result["sources"]}
        assert origins == {"chunk", "wiki", "graph"}
        assert result["wikiHits"][0]["pageId"] == 5
        assert any("log4j" in f for f in result["graphFacts"])

    def test_explicit_wiki_flag_adds_node_in_fast_path(self):
        orch = _make()
        events, result = _run(orch, "什么是SQL注入", RagParams(wiki=True))
        assert "wiki_retriever" in result["nodesExecuted"]
        assert "planner" not in result["nodesExecuted"]


# ---------------------------------------------------------------- 事件契约

class TestEventContract:
    def test_all_events_carry_unified_fields(self):
        orch = _make()
        events, result = _run(orch, "什么是SQL注入")
        assert events, "必须产出事件流"
        for e in events:
            assert e["task_id"] == "task-1"
            assert e["event_type"]
            assert e["timestamp"]
            assert "summary" in e and "error" in e and "data" in e
            assert "duration_ms" in e
        types = [e["event_type"] for e in events]
        assert types[0] == "task_start"
        assert types[-1] == "task_done"
        assert "delta" in types  # 流式生成事件

    def test_node_events_have_name_and_status(self):
        orch = _make()
        events, _ = _run(orch, "什么是SQL注入")
        node_events = [e for e in events if e["event_type"].startswith("node_")]
        assert node_events
        for e in node_events:
            assert e["node_name"]
            assert e["status"] in {"running", "done", "error", "skipped"}
        # 每个执行节点都有 start/done 配对
        done_nodes = {e["node_name"] for e in events
                      if e["event_type"] == "node_done"}
        start_nodes = {e["node_name"] for e in events
                       if e["event_type"] == "node_start"}
        assert done_nodes <= start_nodes


# ---------------------------------------------------------------- 失败与恢复

class TestFailureHandling:
    def test_critical_node_failure_fails_task_after_retry(self):
        retriever = FakeRetriever(fail=True)
        orch = _make(retriever=retriever)
        events = list(orch.run("task-1", "什么是SQL注入", [1]))
        # 可重试节点: 实际调用 2 次
        assert retriever.call_count == 2
        errors = [e for e in events if e["event_type"] == "node_error"]
        assert errors and errors[0]["node_name"] == "hybrid_retriever"
        assert errors[0]["error"]
        failed = [e for e in events if e["event_type"] == "task_failed"]
        assert failed and "hybrid_retriever" in failed[0]["error"]
        assert not [e for e in events if e["event_type"] == "task_done"]

    def test_optional_node_failure_degrades_and_continues(self):
        graph = _graph_fn(fail=True)
        wiki = FakeWiki(hits=[{"pageId": 5, "title": "t", "knowledgeBaseId": 1,
                               "snippet": "s", "score": 0.7}])
        orch = _make(wiki=wiki, graph=graph)
        events, result = _run(orch, "CVE-2021-44228 影响哪些组件, 与JNDI注入有什么关系?")
        errors = [e for e in events if e["event_type"] == "node_error"]
        assert errors and errors[0]["node_name"] == "graph_explorer"
        assert result, "可选节点失败不阻塞任务"
        assert result["answer"]
        assert result["graphFacts"] == []

    def test_planner_failure_falls_back_to_default_plan(self):
        class _BrokenPlannerLLM(FakeAgentLLM):
            def chat(self, messages, temperature=0.3, max_tokens=None):
                raise RuntimeError("规划超时")

        orch = _make(llm=_BrokenPlannerLLM())
        events, result = _run(orch, "CVE-2021-44228 影响哪些组件, 与JNDI注入有什么关系?")
        # planner 可选: 失败后走默认计划, 任务仍完成
        assert result and result["plan"]["needGraph"] is True
        assert "回退" in result["plan"]["reason"] or result["plan"]["steps"] == []


class TestCancellation:
    def test_cancel_before_generation_preserves_partial_state(self):
        orch = _make(cancel=lambda: True)
        events = list(orch.run("task-1", "什么是SQL注入", [1]))
        assert [e["event_type"] for e in events][-1] == "task_cancelled"
        assert not [e for e in events if e["event_type"] == "delta"]
        assert not [e for e in events if e["event_type"] == "task_done"]


# ---------------------------------------------------------------- 引用核验集成

class TestCitationIntegration:
    def test_out_of_range_citation_stripped_from_answer(self):
        llm = FakeAgentLLM(answer="[1] 参数化查询有效。 [3] 越界引用应被剔除。")
        orch = _make(llm=llm)
        events, result = _run(orch, "什么是SQL注入")
        assert len(result["sources"]) == 2
        assert "[3]" not in result["answer"]
        assert "[1]" in result["answer"]
        assert result["citationReport"]["invalidCitations"] == [3]
        warnings = [e for e in events if e["event_type"] == "citation_warning"]
        assert warnings

    def test_answer_without_citations_warns(self):
        llm = FakeAgentLLM(answer="没有任何引用标注的回答。")
        orch = _make(llm=llm)
        events, result = _run(orch, "什么是SQL注入")
        assert result["citationReport"]["warnings"]
        assert result["citationReport"]["unusedSources"] == [1, 2]


class TestRunSync:
    def test_run_sync_returns_final_result_and_events(self):
        orch = _make()
        result, events = orch.run_sync("task-9", "什么是SQL注入", [1])
        assert result and result["answer"]
        assert events and events[-1]["event_type"] == "task_done"
