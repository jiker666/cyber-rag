"""CYBERRAG X 知识编译器与 Wiki 检索测试(离线 Fake 栈)。"""
import pytest

from app.vectorstore.chroma_store import ChunkData, ChromaStore
from app.wiki.compiler import compile_document
from app.wiki.searcher import WikiSearcher, build_index_text


@pytest.fixture()
def doc_store(memory_store: ChromaStore):
    """预置一份已入库文档(SQL 注入知识, 3 个分块)。"""
    chunks = [
        ChunkData(content="SQL注入是将恶意SQL语句插入查询参数的攻击技术, 攻击者可借此读取或篡改数据。",
                  document_id=11, document_name="SQL注入防护指南.md",
                  knowledge_base_id=1, chunk_index=0, source="SQL注入防护指南.md"),
        ChunkData(content="防御SQL注入应使用参数化查询和预编译语句, 并对输入做白名单校验。",
                  document_id=11, document_name="SQL注入防护指南.md",
                  knowledge_base_id=1, chunk_index=1, source="SQL注入防护指南.md"),
        ChunkData(content="最小权限原则可显著降低SQL注入的危害范围, 数据库账号不应使用root。",
                  document_id=11, document_name="SQL注入防护指南.md",
                  knowledge_base_id=1, chunk_index=2, source="SQL注入防护指南.md"),
    ]
    vectors = [[0.1] * 64] * 3
    memory_store.add_chunks(1, chunks, vectors)
    return memory_store


class TestCompileRuleMode:
    def test_rule_compile_creates_pages_with_evidence(self, doc_store, monkeypatch):
        monkeypatch.setattr("app.wiki.compiler.get_vector_store", lambda: doc_store)
        result = compile_document(1, 11, "SQL注入防护指南.md", llm=None, use_llm=False)
        assert result.chunk_count == 3
        assert result.llm_used is False
        assert len(result.pages) >= 1
        # 每个页面都有证据引用
        for page in result.pages:
            assert page.op == "create"
            assert page.generated_by == "rule"
            assert page.status == "NEEDS_REVIEW"
            assert page.source_refs
            assert page.source_refs[0].document_id == 11
        # 实体抽取产出图谱数据
        names = [e["name"] for e in result.entities]
        assert "sql注入" in names
        assert any(r["type"] == "MITIGATED_BY" for r in result.relations)
        for rel in result.relations:
            assert rel["evidenceText"]  # 关系必须绑定证据

    def test_recompile_updates_existing_page(self, doc_store, monkeypatch):
        monkeypatch.setattr("app.wiki.compiler.get_vector_store", lambda: doc_store)
        first = compile_document(1, 11, "SQL注入防护指南.md", llm=None, use_llm=False)
        titles = [p.title for p in first.pages]
        existing = [
            {"pageId": 100 + i, "title": t, "pageType": "technique",
             "summary": "旧摘要", "contentMd": f"# {t}\n\n旧内容。", "version": 1,
             "entityRefs": [t]}
            for i, t in enumerate(titles)
        ]
        second = compile_document(1, 11, "SQL注入防护指南.md",
                                  existing_pages=existing, llm=None, use_llm=False)
        assert second.pages
        for page in second.pages:
            assert page.op == "update"
            assert page.page_id is not None
            assert page.change_summary  # 变更摘要必填
            assert "待并入的新证据" in page.content_md or page.generated_by == "llm"

    def test_empty_document_returns_empty(self, doc_store, monkeypatch):
        monkeypatch.setattr("app.wiki.compiler.get_vector_store", lambda: doc_store)
        result = compile_document(1, 999, "不存在.md", llm=None, use_llm=False)
        assert result.pages == []
        assert result.chunk_count == 0


class TestCompileLLMMode:
    def test_llm_merge_reports_conflicts(self):
        """LLM 合并输出 conflicts 时页面标记 CONFLICT(单元级: 直接测合并函数)。"""
        from app.wiki.compiler import _merge_existing_page
        from app.wiki.extraction import ExtractedFact

        class _MergeLLM:
            name = "merge"
            model = "merge"

            def chat(self, messages, temperature=0.3, max_tokens=None):
                from app.llm.base import LLMResult

                return LLMResult(content=(
                    '{"content_md": "# sql注入\\n\\n合并后内容, 保留参数化查询。", '
                    '"change_summary": "新增防御措施并标记冲突", '
                    '"conflicts": [{"description": "旧页面称可拼接SQL, 新文档要求参数化", '
                    '"old": "拼接", "new": "参数化"}]}'
                ), prompt_tokens=10, completion_tokens=10, total_tokens=20)

        facts = [ExtractedFact(
            topic="sql注入", statement="应使用参数化查询。",
            evidence_chunk_index=1, evidence_text="防御SQL注入应使用参数化查询",
        )]
        from app.wiki.compiler import PageSourceRef

        page = _merge_existing_page(
            True, _MergeLLM(),
            matched={"pageId": 50, "title": "sql注入", "pageType": "technique",
                     "summary": "", "contentMd": "# sql注入\n\n旧内容: 可拼接SQL。",
                     "version": 1, "entityRefs": ["sql注入"]},
            topic="sql注入", facts=facts,
            source_refs=[PageSourceRef(document_id=11, chunk_index=1, page_no=None,
                                       evidence_text="防御SQL注入应使用参数化查询")],
            aggregated=_empty_extraction(),
        )
        assert page.op == "update"
        assert page.status == "CONFLICT"
        assert page.conflicts and "参数化" in page.conflicts[0]["new"]
        assert page.generated_by == "llm"

    def test_llm_merge_without_conflict_published(self):
        from app.wiki.compiler import PageSourceRef, _merge_existing_page
        from app.wiki.extraction import ExtractedFact

        class _CleanMergeLLM:
            name = "merge2"
            model = "merge2"

            def chat(self, messages, temperature=0.3, max_tokens=None):
                from app.llm.base import LLMResult

                return LLMResult(content=(
                    '{"content_md": "# sql注入\\n\\n合并后内容。", '
                    '"change_summary": "补充新证据", "conflicts": []}'
                ), prompt_tokens=10, completion_tokens=10, total_tokens=20)

        facts = [ExtractedFact(topic="sql注入", statement="最小权限可降低危害。",
                               evidence_chunk_index=2, evidence_text="最小权限原则可显著降低SQL注入的危害范围")]
        page = _merge_existing_page(
            True, _CleanMergeLLM(),
            matched={"pageId": 51, "title": "sql注入", "pageType": "technique",
                     "summary": "", "contentMd": "# sql注入\n\n旧内容。", "version": 2,
                     "entityRefs": []},
            topic="sql注入", facts=facts,
            source_refs=[PageSourceRef(document_id=11, chunk_index=2, page_no=None,
                                       evidence_text="最小权限原则")],
            aggregated=_empty_extraction(),
        )
        assert page.status == "PUBLISHED"
        assert page.conflicts == []


def _empty_extraction():
    from app.wiki.extraction import ExtractionResult

    return ExtractionResult()


class TestWikiSearcher:
    def test_index_and_search_roundtrip(self, doc_store):
        searcher = WikiSearcher(store=doc_store)
        searcher.index_page(1, 7, "SQL注入", "SQL注入防御知识",
                            "# SQL注入\n参数化查询与预编译语句是核心防御手段。")
        hits = searcher.search([1], "参数化查询怎么防御注入")
        assert len(hits) >= 1
        assert hits[0]["pageId"] == 7
        assert hits[0]["title"] == "SQL注入"
        assert hits[0]["score"] > 0

    def test_remove_page(self, doc_store):
        searcher = WikiSearcher(store=doc_store)
        searcher.index_page(1, 8, "XSS", "跨站脚本", "# XSS\n输出编码。")
        searcher.remove_page(1, 8)
        assert searcher.search([1], "输出编码 XSS") == []

    def test_search_isolated_between_kbs(self, doc_store):
        searcher = WikiSearcher(store=doc_store)
        searcher.index_page(1, 9, "CSRF", "跨站请求伪造", "# CSRF\nSameSite Cookie。")
        assert searcher.search([2], "CSRF SameSite") == []

    def test_build_index_text_limits_length(self):
        text = build_index_text("标题", "摘要", "x" * 5000)
        assert len(text) < 2400


class TestEndToEndCompileAndSearch:
    def test_compiled_page_is_searchable(self, doc_store, monkeypatch):
        """最小闭环: 入库文档 → 规则编译 → 页面索引(编译产物由 Java 落库后回调索引)。"""
        import app.wiki.searcher as searcher_mod

        monkeypatch.setattr("app.wiki.compiler.get_vector_store", lambda: doc_store)
        monkeypatch.setattr(searcher_mod, "_searcher", None)  # 重置单例避免跨测试污染
        searcher = searcher_mod.WikiSearcher(store=doc_store)
        result = compile_document(1, 11, "SQL注入防护指南.md", llm=None, use_llm=False)
        searcher.index_page(1, 101, "sql注入", "注入攻击知识",
                            "\n".join(p.content_md for p in result.pages)[:1500])
        hits = searcher.search([1], "SQL注入 如何防御")
        assert hits and hits[0]["pageId"] == 101
