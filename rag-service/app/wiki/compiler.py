"""知识编译器: 原始文档分块 → 实体/关系/事实抽取 → Wiki 页面生成/更新 → 关联。

流水线(可独立执行, 幂等):
  chunks(chroma) → 逐块抽取(规则必行 + LLM 结构化增强)
    → 跨块聚合去重 → 按主题实体分组 → 页面新建/更新判定
    → LLM 页面生成(或规则模板回退) → 页面互链 → 冲突检测(LLM 合并时)

原始文档是证据层, Wiki 页面是知识层: 每个页面携带 source_refs(文档/块/原文),
任何重要结论可追溯到原始文档片段。LLM 不可用时回退规则模板(页面标记 NEEDS_REVIEW)。
"""
import logging
import re
import time
from dataclasses import dataclass, field

from app.rag.analyzer import ATTACK_TECH_ZH, DEFENSE_TECH_ZH
from app.vectorstore.chroma_store import get_vector_store
from app.wiki.extraction import (
    ExtractionResult,
    ExtractedFact,
    ExtractedRelation,
    llm_extract_chunk,
    merge_results,
    normalize_entity_name,
    rule_extract_chunk,
)

logger = logging.getLogger("cyber-rag.wiki.compiler")

# 页面生成阈值: 主题实体的最少事实数/提及数(低于则不建页面, 防碎片化)
MIN_FACTS_FOR_PAGE = 2
MIN_MENTIONS_FOR_PAGE = 2
# 单文档最多生成页面数(防爆页; 超出按提及数截断)
MAX_PAGES_PER_DOCUMENT = 12
# 参与抽取的 Chunk 上限(长文档截断, 保证编译时延可控)
MAX_CHUNKS_PER_COMPILE = 40

PAGE_TYPE_BY_ENTITY = {
    "CVE": "vulnerability",
    "CWE": "vulnerability",
    "ATTACK_TECH": "technique",
    "DEFENSE": "mitigation",
    "PRODUCT": "concept",
}


@dataclass
class PageSourceRef:
    document_id: int
    chunk_index: int
    page_no: int | None
    evidence_text: str

    def to_dict(self) -> dict:
        return {
            "documentId": self.document_id,
            "chunkIndex": self.chunk_index,
            "pageNo": self.page_no,
            "evidenceText": self.evidence_text[:400],
        }


@dataclass
class CompiledPage:
    """编译产出的页面操作(create/update), 由 Java 持久化到 MySQL。"""

    op: str  # create | update
    page_id: int | None  # update 时目标页面 ID
    title: str
    page_type: str
    summary: str
    content_md: str
    tags: list[str]
    entity_refs: list[str]
    source_refs: list[PageSourceRef]
    change_summary: str = ""
    conflicts: list[dict] = field(default_factory=list)
    generated_by: str = "llm"  # llm | rule
    status: str = "PUBLISHED"  # 规则回退/低置信 → NEEDS_REVIEW

    def to_dict(self) -> dict:
        return {
            "op": self.op,
            "pageId": self.page_id,
            "title": self.title,
            "pageType": self.page_type,
            "summary": self.summary,
            "contentMd": self.content_md,
            "tags": self.tags,
            "entityRefs": self.entity_refs,
            "sourceRefs": [s.to_dict() for s in self.source_refs],
            "changeSummary": self.change_summary,
            "conflicts": self.conflicts,
            "generatedBy": self.generated_by,
            "status": self.status,
        }


@dataclass
class CompileResult:
    pages: list[CompiledPage] = field(default_factory=list)
    entities: list[dict] = field(default_factory=list)
    relations: list[dict] = field(default_factory=list)
    chunk_count: int = 0
    llm_used: bool = False
    llm_failures: int = 0
    duration_ms: int = 0

    def to_dict(self) -> dict:
        return {
            "pages": [p.to_dict() for p in self.pages],
            "entities": self.entities,
            "relations": self.relations,
            "chunkCount": self.chunk_count,
            "llmUsed": self.llm_used,
            "llmFailures": self.llm_failures,
            "durationMs": self.duration_ms,
            "pagesCreated": sum(1 for p in self.pages if p.op == "create"),
            "pagesUpdated": sum(1 for p in self.pages if p.op == "update"),
        }


# ---------------------------------------------------------------- 页面生成 Prompt

PAGE_GEN_SYSTEM_PROMPT = """你是网络安全知识库的 Wiki 编辑。基于给定的"已验证事实"撰写一篇 Wiki 页面(Markdown)。
严格要求:
1. 只使用给出的事实, 不得补充外部知识或推断。
2. 每条事实的证据片段以 > 引用块形式附在对应小节之后, 保持可追溯。
3. 结构: 开头一段摘要(不超过 80 字); 然后按逻辑分节(## 标题); 结尾"## 关联知识"列出相关实体名。
4. 输出纯 Markdown, 不要代码块包裹, 不要解释。"""

PAGE_MERGE_SYSTEM_PROMPT = """你是网络安全知识库的 Wiki 编辑。已有页面与来自新文档的事实需要合并。
严格要求:
1. 保留已有页面正确的内容, 将新事实自然融入, 不得删除仍然正确的旧内容。
2. 如果新事实与旧内容矛盾(同一问题给出不同结论), 不要擅自取舍: 保留两者并输出 conflicts 数组说明。
3. 输出 JSON: {"content_md": "合并后完整 Markdown", "change_summary": "本次变更摘要(60字内)",
   "conflicts": [{"description": "...", "old": "...", "new": "..."}]}
   conflicts 无矛盾时为空数组。content_md 中的新事实同样附证据引用块。"""


def compile_document(
    knowledge_base_id: int,
    document_id: int,
    document_name: str,
    existing_pages: list[dict] | None = None,
    llm=None,
    use_llm: bool = True,
) -> CompileResult:
    """知识编译入口(幂等: 重复编译同一文档产生相同页面集合, 更新而非重复创建)。"""
    start = time.perf_counter()
    existing_pages = existing_pages or []
    result = CompileResult()

    # 1. 读取文档全部分块(证据层)
    store = get_vector_store()
    chunks = store.get_by_document(knowledge_base_id, document_id)
    result.chunk_count = len(chunks)
    if not chunks:
        logger.warning("知识编译: 文档无分块 kb=%s doc=%s", knowledge_base_id, document_id)
        return result
    chunks = chunks[:MAX_CHUNKS_PER_COMPILE]

    # 2. 逐块抽取: 规则层必行(零成本), LLM 层增强(带重试与校验)
    llm_active = use_llm and llm is not None
    per_chunk: list[ExtractionResult] = []
    for chunk in chunks:
        text = chunk["content"]
        meta = chunk["metadata"]
        idx = int(meta.get("chunk_index", 0))
        merged = rule_extract_chunk(text, idx)
        if llm_active:
            enriched, ok = llm_extract_chunk(llm, text, idx, document_name)
            if ok:
                result.llm_used = True
                merged = merge_results([merged, enriched])
            else:
                result.llm_failures += 1
        per_chunk.append(merged)
    aggregated = merge_results(per_chunk)

    # 2b. 文档级共现补全(规则层, 零 LLM): 主题式文档中"攻击定义"与"防御措施"常分处
    #     不同 Chunk, 同块共现会漏检文档明确陈述的关联。放宽到文档内共现, 证据绑定
    #     目标实体首次出现 Chunk 的真实原文; 置信度降档, 前端以低置信样式区分推断强度。
    first_seen: dict[str, tuple[int, str]] = {}
    for chunk, res in zip(chunks, per_chunk):
        excerpt = str(chunk["content"]).strip()[:160]
        for e in res.entities:
            key = normalize_entity_name(e.name)
            if key not in first_seen:
                first_seen[key] = (int(chunk["metadata"].get("chunk_index", 0)), excerpt)

    existing_rel_keys = {
        (normalize_entity_name(r.source_name), r.relation_type, normalize_entity_name(r.target_name))
        for r in aggregated.relations
    }

    def _doc_level(src_names: list[str], tgt_names: list[str], rtype: str, conf: float) -> None:
        for s in src_names:
            for t in tgt_names:
                if (normalize_entity_name(s), rtype, normalize_entity_name(t)) in existing_rel_keys:
                    continue  # 同块证据版本已存在(更高置信), 不重复降档
                anchor = first_seen.get(normalize_entity_name(t))
                if not anchor:
                    continue
                aggregated.relations.append(ExtractedRelation(
                    source_name=s, target_name=t, relation_type=rtype,
                    evidence_chunk_index=anchor[0], evidence_text=anchor[1],
                    confidence=conf, extraction_method="rule",
                ))

    by_type: dict[str, list] = {}
    for e in aggregated.entities:
        by_type.setdefault(e.entity_type, []).append(e)
    for group in by_type.values():
        group.sort(key=lambda e: e.mention_count, reverse=True)
    atks = [e.name for e in by_type.get("ATTACK_TECH", [])[:3]]
    dfns = [e.name for e in by_type.get("DEFENSE", [])[:4]]
    prods = [e.name for e in by_type.get("PRODUCT", [])[:3]]
    cves = [e.name for e in by_type.get("CVE", [])[:3]]
    cwes = [e.name for e in by_type.get("CWE", [])[:2]]
    _doc_level(atks, dfns, "MITIGATED_BY", 0.55)
    _doc_level(cves, cwes, "BELONGS_TO_CWE", 0.6)
    _doc_level(cves, prods, "AFFECTS_PRODUCT", 0.55)
    _doc_level(atks, prods, "RELATED_ATTACK", 0.5)

    # 3. 实体/关系结构化输出(Java 持久化图谱; 关系已全部绑定证据)
    result.entities = [e.to_dict() for e in aggregated.entities]
    result.relations = [
        {**r.to_dict(), "evidenceDocumentId": document_id} for r in aggregated.relations
    ]

    # 4. 事实按主题分组 → 页面候选
    facts_by_topic: dict[str, list[ExtractedFact]] = {}
    for fact in aggregated.facts:
        facts_by_topic.setdefault(fact.topic, []).append(fact)
    # 无 LLM 时以规则实体+关系证据构造主题候选(诚实降级: 模板页面)
    entity_by_name: dict[str, dict] = {}
    for e in aggregated.entities:
        entity_by_name[e.name] = e.to_dict()

    candidates: list[tuple[str, list[ExtractedFact], int]] = []
    for topic, facts in facts_by_topic.items():
        mentions = entity_by_name.get(topic, {}).get("mentionCount", 0)
        candidates.append((topic, facts, mentions))
    # 规则兜底: 提及数高的实体即使无 LLM 事实也生成页面(基于关系证据)
    for name, ent in entity_by_name.items():
        if name not in facts_by_topic and ent.get("mentionCount", 0) >= MIN_MENTIONS_FOR_PAGE:
            rel_facts = [
                ExtractedFact(
                    topic=name,
                    statement=f"文档陈述了其与「{r.target_name if r.source_name == name else r.source_name}」的关联。",
                    evidence_chunk_index=r.evidence_chunk_index,
                    evidence_text=r.evidence_text,
                    confidence=r.confidence,
                )
                for r in aggregated.relations
                if r.source_name == name or r.target_name == name
            ]
            if rel_facts:
                candidates.append((name, rel_facts, ent["mentionCount"]))
    candidates.sort(key=lambda c: (len(c[1]), c[2]), reverse=True)
    candidates = candidates[:MAX_PAGES_PER_DOCUMENT]

    # 5. 新建/更新判定 + 页面生成
    existing_by_key: dict[str, dict] = {}
    for p in existing_pages:
        existing_by_key[normalize_entity_name(str(p.get("title") or ""))] = p
        for ref in p.get("entityRefs") or []:
            existing_by_key.setdefault(normalize_entity_name(str(ref)), p)

    chunk_meta_by_index = {
        int(c["metadata"].get("chunk_index", 0)): c["metadata"] for c in chunks
    }
    for topic, facts, _mentions in candidates:
        ent = entity_by_name.get(topic, {})
        page_type = PAGE_TYPE_BY_ENTITY.get(ent.get("type", ""), "concept")
        source_refs = [
            PageSourceRef(
                document_id=document_id,
                chunk_index=f.evidence_chunk_index,
                page_no=chunk_meta_by_index.get(f.evidence_chunk_index, {}).get("page"),
                evidence_text=f.evidence_text,
            )
            for f in facts
        ]
        matched = existing_by_key.get(normalize_entity_name(topic))
        if matched is None:
            page = _generate_new_page(llm_active and result.llm_used, llm, topic, page_type,
                                      ent, facts, source_refs, aggregated)
        else:
            page = _merge_existing_page(llm_active and result.llm_used, llm, matched,
                                        topic, facts, source_refs, aggregated)
        result.pages.append(page)

    # 6. 页面互链(共享实体引用 → linked_page_ids 由 Java 落库时解析, 这里输出实体重叠)
    _link_pages(result.pages)
    result.duration_ms = int((time.perf_counter() - start) * 1000)
    logger.info(
        "知识编译完成: kb=%s doc=%s(%s), chunks=%d, pages=%d(create %d/update %d), entities=%d, relations=%d, llm=%s",
        knowledge_base_id, document_id, document_name, result.chunk_count,
        len(result.pages), sum(1 for p in result.pages if p.op == "create"),
        sum(1 for p in result.pages if p.op == "update"),
        len(result.entities), len(result.relations), result.llm_used,
    )
    return result


# ---------------------------------------------------------------- 页面生成

def _facts_block(facts: list[ExtractedFact]) -> str:
    lines = []
    for i, f in enumerate(facts, 1):
        lines.append(f"{i}. {f.statement}")
        lines.append(f"   > 证据: {f.evidence_text[:160]}")
    return "\n".join(lines)


def _generate_new_page(llm_ok: bool, llm, topic: str, page_type: str,
                       ent: dict, facts: list[ExtractedFact],
                       source_refs: list[PageSourceRef],
                       aggregated: ExtractionResult) -> CompiledPage:
    related = [
        r.target_name if r.source_name == topic else r.source_name
        for r in aggregated.relations if topic in (r.source_name, r.target_name)
    ][:8]
    if llm_ok:
        from app.llm.base import LLMMessage

        try:
            resp = llm.chat(
                messages=[
                    LLMMessage(role="system", content=PAGE_GEN_SYSTEM_PROMPT),
                    LLMMessage(role="user", content=(
                        f"页面主题: {topic}\n类型: {page_type}\n实体描述: {ent.get('description', '')}\n"
                        f"相关实体: {', '.join(related)}\n\n已验证事实:\n{_facts_block(facts)}"
                    )),
                ],
                temperature=0.2,
                max_tokens=2600,
            )
            content = (resp.content or "").strip()
            if content and len(content) > 80:
                summary_match = re.search(r"^([^#>\n]{20,90})", content, re.MULTILINE)
                return CompiledPage(
                    op="create", page_id=None, title=topic, page_type=page_type,
                    summary=(summary_match.group(1).strip() if summary_match else f"关于{topic}的安全知识"),
                    content_md=content,
                    tags=_derive_tags(topic, page_type),
                    entity_refs=[topic] + related[:6],
                    source_refs=source_refs,
                    generated_by="llm", status="PUBLISHED",
                )
        except Exception as e:
            logger.warning("LLM 页面生成失败(%s), 回退规则模板: %s", topic, e)
    # 规则模板回退(诚实降级: 标记待审核)
    content = _rule_template_page(topic, page_type, ent, facts, related)
    return CompiledPage(
        op="create", page_id=None, title=topic, page_type=page_type,
        summary=f"{topic} 的自动化知识条目(规则编译, 待人工审核)",
        content_md=content, tags=_derive_tags(topic, page_type),
        entity_refs=[topic] + related[:6], source_refs=source_refs,
        generated_by="rule", status="NEEDS_REVIEW",
    )


def _rule_template_page(topic: str, page_type: str, ent: dict,
                        facts: list[ExtractedFact], related: list[str]) -> str:
    type_label = {"vulnerability": "弱点", "technique": "攻击技术",
                  "mitigation": "防御措施", "concept": "概念"}.get(page_type, "知识条目")
    lines = [f"# {topic}", "", f"**类型**: {type_label}", ""]
    if ent.get("description"):
        lines += [ent["description"], ""]
    lines += ["## 文档陈述", ""]
    for f in facts:
        lines.append(f"- {f.statement}")
        lines.append(f"  > 证据: {f.evidence_text[:160]}")
    if related:
        lines += ["", "## 关联知识", "", "、".join(related)]
    lines += ["", "---", "*本页面由规则编译器自动生成(未使用 LLM 润色), 待人工审核。*"]
    return "\n".join(lines)


def _merge_existing_page(llm_ok: bool, llm, matched: dict,
                         topic: str, facts: list[ExtractedFact],
                         source_refs: list[PageSourceRef],
                         aggregated: ExtractionResult) -> CompiledPage:
    old_content = str(matched.get("contentMd") or matched.get("content_md") or "")
    page_type = str(matched.get("pageType") or matched.get("page_type") or "concept")
    old_version = int(matched.get("version") or 1)
    related = [
        r.target_name if r.source_name == topic else r.source_name
        for r in aggregated.relations if topic in (r.source_name, r.target_name)
    ][:6]
    conflicts: list[dict] = []
    if llm_ok and old_content:
        from app.llm.base import LLMMessage
        from app.wiki.extraction import _parse_json_block

        try:
            resp = llm.chat(
                messages=[
                    LLMMessage(role="system", content=PAGE_MERGE_SYSTEM_PROMPT),
                    LLMMessage(role="user", content=(
                        f"已有页面(v{old_version}):\n{old_content[:3000]}\n\n"
                        f"新文档事实:\n{_facts_block(facts)}"
                    )),
                ],
                temperature=0.2,
                max_tokens=3000,
            )
            data = _parse_json_block(resp.content or "")
            if data and data.get("content_md"):
                content = str(data["content_md"]).strip()
                raw_conflicts = data.get("conflicts") or []
                if isinstance(raw_conflicts, list):
                    conflicts = [c for c in raw_conflicts if isinstance(c, dict)][:10]
                status = "CONFLICT" if conflicts else "PUBLISHED"
                return CompiledPage(
                    op="update", page_id=int(matched.get("pageId") or matched.get("id") or 0),
                    title=topic, page_type=page_type,
                    summary=str(data.get("change_summary") or "合并新文档事实")[:200],
                    content_md=content,
                    tags=_derive_tags(topic, page_type),
                    entity_refs=[topic] + related,
                    source_refs=source_refs,
                    change_summary=str(data.get("change_summary") or "合并新文档事实")[:200],
                    conflicts=conflicts, generated_by="llm", status=status,
                )
        except Exception as e:
            logger.warning("LLM 页面合并失败(%s), 回退追加模式: %s", topic, e)
    # 追加式更新(无 LLM 或合并失败): 保留旧内容 + 追加新证据小节, 标记待审核
    addition = ["", "## 待并入的新证据(来自新文档)", ""]
    for f in facts:
        addition.append(f"- {f.statement}")
        addition.append(f"  > 证据: {f.evidence_text[:160]}")
    addition += ["", "*以上内容为自动追加, 待人工审核合并。*"]
    return CompiledPage(
        op="update", page_id=int(matched.get("pageId") or matched.get("id") or 0),
        title=topic, page_type=page_type,
        summary=str(matched.get("summary") or "")[:200],
        content_md=(old_content + "\n".join(addition))[:60000],
        tags=_derive_tags(topic, page_type),
        entity_refs=[topic] + related,
        source_refs=source_refs,
        change_summary="追加新文档证据(待审核)", conflicts=conflicts,
        generated_by="rule", status="NEEDS_REVIEW",
    )


def _derive_tags(topic: str, page_type: str) -> list[str]:
    tags = [page_type]
    for tech in list(ATTACK_TECH_ZH) + list(DEFENSE_TECH_ZH):
        if tech.lower() in topic.lower():
            tags.append(tech)
            break
    return tags[:4]


def _link_pages(pages: list[CompiledPage]) -> None:
    """共享实体引用的页面互链(输出到 entity_refs 的交集由 Java 解析为 linked_page_ids)。"""
    by_ref: dict[str, list[int]] = {}
    for i, p in enumerate(pages):
        for ref in p.entity_refs:
            by_ref.setdefault(normalize_entity_name(ref), []).append(i)
    for indexes in by_ref.values():
        if len(indexes) > 1:
            for i in indexes:
                page = pages[i]
                for j in indexes:
                    if i != j and pages[j].title not in page.entity_refs:
                        page.entity_refs.append(pages[j].title)
                page.entity_refs = page.entity_refs[:12]
