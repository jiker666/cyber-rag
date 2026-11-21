"""CYBERRAG X 引用核验 + 图检索测试(离线 Fake Java 客户端)。"""
import pytest

from app.citation.verifier import verify_citations
from app.graph.retrieval import GraphRetrievalResult, extract_query_entities, graph_expand
from app.rag.analyzer import analyze_query


class TestCitationVerifier:
    def test_valid_marks_kept(self):
        report = verify_citations("[1] 参数化查询可缓解注入 [2] 还需最小权限。", 2)
        assert report.valid == [1, 2]
        assert report.invalid == []
        assert report.cleaned_answer.startswith("[1]")
        assert report.unused_sources == []

    def test_out_of_range_mark_stripped(self):
        report = verify_citations("[1] 结论甲。 [5] 结论乙。", 2)
        assert 5 in report.invalid
        assert "[5]" not in report.cleaned_answer
        assert "[1]" in report.cleaned_answer  # 有效标注保留
        assert any("无效" in w for w in report.warnings)

    def test_zero_mark_and_garbage_rejected(self):
        report = verify_citations("[0] 越界 [999] 越界。", 3)
        assert report.invalid == [0, 999]
        assert "[0]" not in report.cleaned_answer

    def test_no_citations_warns(self):
        report = verify_citations("没有任何标注的回答。", 3)
        assert report.valid == []
        assert report.unused_sources == [1, 2, 3]
        assert any("未使用" in w for w in report.warnings)

    def test_marks_without_sources_warns(self):
        report = verify_citations("[1] 有标注但无来源。", 0)
        assert report.warnings
        assert 1 in report.invalid

    def test_empty_answer(self):
        report = verify_citations("", 3)
        assert report.total_marks == 0
        assert report.cleaned_answer == ""


# ---------------------------------------------------------------- 图检索

_GRAPH_FIXTURE = {
    "entities": [
        {"id": 1, "name": "CVE-2021-44228", "type": "CVE"},
        {"id": 2, "name": "log4j", "type": "PRODUCT"},
        {"id": 3, "name": "JNDI注入", "type": "ATTACK_TECH"},
        {"id": 4, "name": "参数化查询", "type": "DEFENSE"},
    ],
    "relations": [
        {"sourceId": 1, "targetId": 2, "type": "AFFECTS_PRODUCT",
         "confidence": 0.95, "evidence_text": "Log4Shell 影响 log4j-core 全版本。",
         "evidence_document_id": 11},
        {"sourceId": 1, "targetId": 3, "type": "RELATED_ATTACK",
         "confidence": 0.9, "evidence_text": "CVE-2021-44228 经 JNDI 注入触发。"},
        {"sourceId": 3, "targetId": 4, "type": "MITIGATED_BY",
         "confidence": 0.3, "evidence_text": "低置信度关系应被过滤。"},  # 低于 0.55
        {"sourceId": 1, "targetId": 2, "type": "AFFECTS_PRODUCT",
         "confidence": 0.88, "evidence_text": "重复关系应被去重。"},  # 同键重复
        {"sourceId": 1, "targetId": 999, "type": "RELATED_ATTACK",
         "confidence": 0.9, "evidence_text": "悬空端点应被跳过。"},  # 端点缺失
    ],
    "truncated": False,
}


class _FakeJavaClient:
    """离线 Java 内部客户端替身。"""

    def __init__(self, payload=None, fail=False, enabled=True):
        self.payload = payload if payload is not None else _GRAPH_FIXTURE
        self.fail = fail
        self.enabled = enabled
        self.calls: list[dict] = []

    def graph_lookup(self, kb_ids, entities, depth=1, max_nodes=60):
        self.calls.append({"kb_ids": list(kb_ids), "entities": list(entities),
                           "depth": depth, "max_nodes": max_nodes})
        if self.fail:
            return None
        return self.payload


class TestGraphExpand:
    def test_expand_filters_dedups_and_converts(self, monkeypatch):
        client = _FakeJavaClient()
        monkeypatch.setattr("app.graph.retrieval.get_java_client", lambda: client)
        analysis = analyze_query("CVE-2021-44228 影响哪些组件")
        result = graph_expand([1], analysis)
        # 过滤: 低置信度/悬空端点剔除; 去重: 同键只留一条
        assert len(result.facts) == 2
        assert result.relation_count == 2
        assert all(f.confidence >= 0.55 for f in result.facts)
        keys = {(f.source_name, f.target_name, f.relation_type) for f in result.facts}
        assert keys == {("CVE-2021-44228", "log4j", "AFFECTS_PRODUCT"),
                        ("CVE-2021-44228", "JNDI注入", "RELATED_ATTACK")}
        # 事实化: 中文关系标签 + 置信度
        sentence = result.facts[0].to_fact_sentence()
        assert "影响组件" in sentence
        # 统一证据编号: 转为 RetrievedChunk 且 origin=graph
        chunks = result.to_chunks(1)
        assert len(chunks) == 2
        assert all(c.origin == "graph" for c in chunks)
        assert all("证据:" in c.content for c in chunks)
        # 种子实体来自查询编号
        assert client.calls and "CVE-2021-44228" in client.calls[0]["entities"]

    def test_max_facts_truncation_keeps_highest_confidence(self, monkeypatch):
        many = {
            "entities": [{"id": i, "name": f"实体{i}", "type": "DEFENSE"} for i in range(1, 4)]
            + [{"id": 0, "name": "sql注入", "type": "ATTACK_TECH"}],
            "relations": [
                {"sourceId": 0, "targetId": i, "type": "MITIGATED_BY",
                 "confidence": round(0.5 + i * 0.1, 2), "evidence_text": f"证据{i}"}
                for i in range(1, 4)
            ],
        }
        monkeypatch.setattr("app.graph.retrieval.get_java_client",
                            lambda: _FakeJavaClient(payload=many))
        analysis = analyze_query("sql注入 如何防御")
        result = graph_expand([1], analysis, max_facts=2)
        assert len(result.facts) == 2
        assert result.facts[0].confidence >= result.facts[1].confidence

    def test_java_failure_degrades_gracefully(self, monkeypatch):
        monkeypatch.setattr("app.graph.retrieval.get_java_client",
                            lambda: _FakeJavaClient(fail=True))
        result = graph_expand([1], analyze_query("CVE-2021-44228 影响"))
        assert result.facts == []
        assert "失败" in (result.error or "")

    def test_disabled_client_reports_error(self, monkeypatch):
        monkeypatch.setattr("app.graph.retrieval.get_java_client",
                            lambda: _FakeJavaClient(enabled=False))
        result = graph_expand([1], analyze_query("CVE-2021-44228 影响"))
        assert result.facts == []
        assert "未配置" in (result.error or "")

    def test_no_seed_entities_short_circuits(self, monkeypatch):
        client = _FakeJavaClient()
        monkeypatch.setattr("app.graph.retrieval.get_java_client", lambda: client)
        result = graph_expand([1], analyze_query("今天天气怎么样"))
        assert result.facts == []
        assert client.calls == []  # 未发起网络请求


class TestSeedExtraction:
    def test_exact_identifiers_prioritized(self):
        analysis = analyze_query("CVE-2021-44228 和 sql注入 的关系")
        seeds = extract_query_entities(analysis)
        assert seeds[0] == "CVE-2021-44228"
        assert len(seeds) <= 8


class TestGraphEvidenceSerialization:
    def test_result_defaults(self):
        result = GraphRetrievalResult()
        assert result.to_chunks(1) == []
        assert result.facts == []
