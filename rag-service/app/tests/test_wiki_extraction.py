"""CYBERRAG X 知识抽取测试: 规则层 / 证据校验 / LLM Schema 校验 / 聚合去重。"""
from app.wiki.extraction import (
    ExtractedFact,
    ExtractionResult,
    find_evidence_span,
    llm_extract_chunk,
    merge_results,
    normalize_entity_name,
    rule_extract_chunk,
)


class TestRuleExtraction:
    def test_attack_defense_cooccurrence_relations(self):
        text = "SQL注入是一种常见攻击。防御SQL注入应使用参数化查询和预编译语句, 并配合最小权限。"
        result = rule_extract_chunk(text, 0)
        names = {(e.name, e.entity_type) for e in result.entities}
        assert ("sql注入", "ATTACK_TECH") in names
        assert ("参数化查询", "DEFENSE") in names
        rels = {(r.source_name, r.relation_type, r.target_name) for r in result.relations}
        assert ("sql注入", "MITIGATED_BY", "参数化查询") in rels
        # 关系必须绑定证据
        for r in result.relations:
            assert r.evidence_text
            assert r.evidence_chunk_index == 0

    def test_structured_identifiers(self):
        text = "CVE-2021-44228(Log4Shell)源于 log4j 组件缺陷, 归类为 CWE-502。"
        result = rule_extract_chunk(text, 3)
        types = {e.entity_type for e in result.entities}
        assert "CVE" in types and "CWE" in types and "PRODUCT" in types
        cve = next(e for e in result.entities if e.entity_type == "CVE")
        assert cve.name == "CVE-2021-44228"

    def test_mention_count_accumulates(self):
        text = "XSS 输出编码可以缓解 XSS。"
        result = rule_extract_chunk(text, 0)
        xss = next(e for e in result.entities if e.name == "xss")
        assert xss.mention_count == 2

    def test_structured_cooccurrence_relations(self):
        # CVE×CWE → BELONGS_TO_CWE; CVE×组件 → AFFECTS_PRODUCT; 攻击技术×组件 → RELATED_ATTACK
        text = "CVE-2021-44228 是 log4j 组件的反序列化漏洞, 归类为 CWE-502, 攻击者利用注入攻击实施利用。"
        result = rule_extract_chunk(text, 0)
        rels = {(r.source_name, r.relation_type, r.target_name) for r in result.relations}
        assert ("CVE-2021-44228", "BELONGS_TO_CWE", "CWE-502") in rels
        assert ("CVE-2021-44228", "AFFECTS_PRODUCT", "log4j") in rels
        assert any(s and t == "log4j" and rt == "RELATED_ATTACK" for s, rt, t in rels)
        for r in result.relations:
            assert r.evidence_text and r.evidence_chunk_index == 0
            assert r.extraction_method == "rule"

    def test_structured_relations_require_same_chunk(self):
        # CVE 与 CWE 不在同一 Chunk 共现 → 不产生跨块关系
        result = rule_extract_chunk("本章只讨论 CVE-2021-44228 的背景。", 0)
        rels = {(r.source_name, r.relation_type, r.target_name) for r in result.relations}
        assert all(rt != "BELONGS_TO_CWE" for _, rt, _ in rels)


class TestEvidenceValidation:
    def test_exact_substring_match(self):
        chunk = "防御SQL注入应使用参数化查询和预编译语句, 配合最小权限。"
        span = find_evidence_span(chunk, "使用参数化查询和预编译语句")
        assert span is not None
        assert "参数化查询" in span

    def test_whitespace_tolerant_match(self):
        chunk = "使用 参数化查询\n和预编译语句"
        span = find_evidence_span(chunk, "使用参数化查询 和预编译语句")
        assert span is not None

    def test_paraphrased_quote_rejected(self):
        chunk = "应使用参数化查询防御注入攻击"
        # 相似度不足的转述应被拒绝
        assert find_evidence_span(chunk, "必须部署WAF来阻挡攻击流量") is None

    def test_short_quote_rejected(self):
        assert find_evidence_span("任意内容", "短") is None

    def test_fuzzy_match_recovers_modified_quote(self):
        chunk = "跨站脚本攻击XSS的防御核心是输出编码与内容安全策略CSP的配合使用"
        # LLM 加了省略号
        span = find_evidence_span(chunk, "XSS的防御核心是输出编码…CSP的配合使用")
        assert span is not None


class TestLLMExtractionValidation:
    def test_valid_output_parsed(self):
        chunk = "SQL注入可通过参数化查询缓解, 这是业界共识。"
        payload = (
            '{"entities":[{"name":"SQL注入","type":"ATTACK_TECH","description":"注入攻击"},'
            '{"name":"参数化查询","type":"DEFENSE"}],'
            '"relations":[{"source":"SQL注入","target":"参数化查询","type":"MITIGATED_BY",'
            '"evidence_quote":"SQL注入可通过参数化查询缓解","confidence":0.95}],'
            '"facts":[{"topic":"SQL注入","statement":"参数化查询可缓解SQL注入",'
            '"evidence_quote":"SQL注入可通过参数化查询缓解","confidence":0.9}]}'
        )
        result, ok = llm_extract_chunk(_ScriptedLLM(payload), chunk, 0, "test.md")
        assert ok is True
        assert len(result.entities) == 2
        assert result.entities[0].extraction_method == "llm"
        assert len(result.relations) == 1
        assert result.relations[0].evidence_text  # 证据已还原绑定
        assert len(result.facts) == 1

    def test_relation_without_evidence_dropped(self):
        chunk = "SQL注入可通过参数化查询缓解。"
        llm = _ScriptedLLM(
            '{"entities":[{"name":"SQL注入","type":"ATTACK_TECH"},'
            '{"name":"参数化查询","type":"DEFENSE"}],'
            '"relations":[{"source":"SQL注入","target":"参数化查询","type":"MITIGATED_BY",'
            '"evidence_quote":"这句证据在原文中不存在","confidence":0.9}]}'
        )
        result, ok = llm_extract_chunk(llm, chunk, 0, "test.md")
        assert ok is True
        assert result.relations == []  # 无证据关系拒绝入库

    def test_unknown_entity_type_dropped(self):
        chunk = "任意文本内容足够长一些来测试。"
        llm = _ScriptedLLM(
            '{"entities":[{"name":"神秘实体","type":"ORGANIZATION"}]}'
        )
        result, ok = llm_extract_chunk(llm, chunk, 0, "test.md")
        assert ok is True
        assert result.entities == []

    def test_dangling_relation_endpoint_dropped(self):
        chunk = "SQL注入可通过参数化查询缓解。"
        payload = (
            '{"entities":[{"name":"SQL注入","type":"ATTACK_TECH"}],'
            '"relations":[{"source":"SQL注入","target":"不存在的实体","type":"MITIGATED_BY",'
            '"evidence_quote":"SQL注入","confidence":0.9}]}'
        )
        result, ok = llm_extract_chunk(_ScriptedLLM(payload), chunk, 0, "test.md")
        assert ok is True
        assert result.relations == []

    def test_llm_failure_falls_back(self):
        class _FailingLLM:
            def chat(self, *a, **k):
                raise RuntimeError("timeout")

        result, ok = llm_extract_chunk(_FailingLLM(), "任意内容", 0, "t.md", max_retries=0)
        assert ok is False
        assert result.entities == []


class TestMerge:
    def test_entity_dedup_and_relation_dedup(self):
        r1 = rule_extract_chunk("SQL注入可用参数化查询防御。", 0)
        r2 = rule_extract_chunk("SQL注入还可用预编译防御。", 1)
        merged = merge_results([r1, r2])
        names = [e.name for e in merged.entities]
        assert names.count("sql注入") == 1
        sql = next(e for e in merged.entities if e.name == "sql注入")
        assert sql.mention_count == 2
        # 关系 (sql注入, MITIGATED_BY, 参数化查询) 跨块只保留一条
        keys = [(r.source_name, r.relation_type, r.target_name) for r in merged.relations]
        assert len(keys) == len(set(keys))


def test_normalize_entity_name():
    assert normalize_entity_name("  CVE-2021-44228 ") == "cve-2021-44228"
    assert normalize_entity_name("SQL 注入") == "sql注入"


class _ScriptedLLM:
    """按脚本返回固定内容的假 LLM。"""

    name = "scripted"
    model = "scripted"

    def __init__(self, content: str):
        self.content = content

    def chat(self, messages, temperature=0.3, max_tokens=None):
        from app.llm.base import LLMResult

        return LLMResult(content=self.content, prompt_tokens=10, completion_tokens=5, total_tokens=15)
