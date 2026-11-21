"""知识抽取: 规则层(零成本, 复用 analyzer 词典/正则) + LLM 层(结构化 JSON, Schema 校验)。

防知识污染的核心约束:
  1. 每条关系/事实必须绑定证据原文(evidence_quote), 校验其为所在 Chunk 的真实子串
     (归一化空白后匹配; 无证据 → 拒绝入库)。
  2. 实体类型/关系类型受枚举约束, LLM 输出经 Schema 校验, 非法值丢弃而非猜测修复。
  3. 重复实体归一化(normalized_name), 多次提及合并 mention_count。
  4. LLM 解析失败重试(≤ max_retries), 仍失败则回退纯规则抽取结果。
"""
import difflib
import json
import logging
import re
from dataclasses import dataclass, field

from app.rag.analyzer import (
    ATTACK_TECH_ZH,
    DEFENSE_TECH_ZH,
    ENTITY_PATTERNS,
    PRODUCT_LEXICON,
)

logger = logging.getLogger("cyber-rag.wiki.extraction")

# 图谱实体类型(与 MySQL graph_entity.entity_type 一致)
ENTITY_TYPES = {"CVE", "CWE", "PRODUCT", "ATTACK_TECH", "DEFENSE", "DOCUMENT", "WIKI_PAGE"}
# 关系类型(与 graph_relation.relation_type 一致)
RELATION_TYPES = {
    "BELONGS_TO_CWE",      # CVE → 弱点类别
    "AFFECTS_PRODUCT",     # CVE/漏洞 → 组件
    "DESCRIBED_BY",        # 实体 → 描述它的文档
    "RELATED_ATTACK",      # 防御/弱点 ↔ 攻击技术
    "MITIGATED_BY",        # 攻击技术/弱点 → 防御措施
    "EXTRACTED_FROM",      # Wiki 页面/实体 → 来源文档
}

# 规则层关系推断: 攻击技术词典与防御技术词典在同一 Chunk 共现 → MITIGATED_BY 候选
# (仅作为候选, 仍需证据绑定; LLM 层负责更准确的语义关系)


@dataclass
class ExtractedEntity:
    name: str
    entity_type: str
    description: str = ""
    aliases: list[str] = field(default_factory=list)
    mention_count: int = 1
    confidence: float = 0.9
    extraction_method: str = "rule"  # rule | llm

    def to_dict(self) -> dict:
        return {
            "name": self.name,
            "type": self.entity_type,
            "description": self.description,
            "aliases": self.aliases,
            "mentionCount": self.mention_count,
            "confidence": round(self.confidence, 3),
            "method": self.extraction_method,
        }


@dataclass
class ExtractedRelation:
    source_name: str
    target_name: str
    relation_type: str
    evidence_chunk_index: int
    evidence_text: str
    confidence: float = 0.8
    extraction_method: str = "rule"

    def to_dict(self) -> dict:
        return {
            "source": self.source_name,
            "target": self.target_name,
            "type": self.relation_type,
            "evidenceChunkIndex": self.evidence_chunk_index,
            "evidenceText": self.evidence_text,
            "confidence": round(self.confidence, 3),
            "method": self.extraction_method,
        }


@dataclass
class ExtractedFact:
    """带证据的事实(页面内容的最小知识单元)。"""

    topic: str  # 所属主题实体名
    statement: str
    evidence_chunk_index: int
    evidence_text: str
    confidence: float = 0.8
    source: str = "llm"  # rule | llm

    def to_dict(self) -> dict:
        return {
            "topic": self.topic,
            "statement": self.statement,
            "evidenceChunkIndex": self.evidence_chunk_index,
            "evidenceText": self.evidence_text,
            "confidence": round(self.confidence, 3),
        }


@dataclass
class ExtractionResult:
    entities: list[ExtractedEntity] = field(default_factory=list)
    relations: list[ExtractedRelation] = field(default_factory=list)
    facts: list[ExtractedFact] = field(default_factory=list)

    def to_dict(self) -> dict:
        return {
            "entities": [e.to_dict() for e in self.entities],
            "relations": [r.to_dict() for r in self.relations],
            "facts": [f.to_dict() for f in self.facts],
        }


def normalize_entity_name(name: str) -> str:
    """实体名归一化: 去空白/小写/统一全角(用于去重唯一键, 不改变展示名)。"""
    return re.sub(r"\s+", "", (name or "").strip()).lower()


def _norm_text(s: str) -> str:
    """证据匹配用的文本归一化: 去全部空白(中文文本中的换行/空格不影响语义)。"""
    return re.sub(r"\s+", "", s or "")


# ---------------------------------------------------------------- 规则层抽取

def rule_extract_chunk(text: str, chunk_index: int, max_evidence_chars: int = 160) -> ExtractionResult:
    """纯规则抽取单个 Chunk: 结构化编号 + 词典命中 + 共现关系候选。

    零 LLM 成本; 词典来自查询分析器(与检索路由共享同一套安全知识先验)。
    """
    result = ExtractionResult()
    lowered = text.lower()
    entities: dict[str, ExtractedEntity] = {}

    def _add(name: str, etype: str, desc: str = "", method_conf: float = 0.95, times: int = 1):
        key = f"{etype}:{normalize_entity_name(name)}"
        if key in entities:
            entities[key].mention_count += times
            return
        e = ExtractedEntity(name=name, entity_type=etype, description=desc,
                            confidence=method_conf, extraction_method="rule")
        e.mention_count = times
        entities[key] = e
        result.entities.append(e)

    # 结构化编号(CVE/CWE/CAPEC/ATT&CK)
    for etype, pattern in ENTITY_PATTERNS.items():
        for m in pattern.finditer(text):
            raw = m.group(0)
            mapped = {"cve": "CVE", "cwe": "CWE", "capec": "ATTACK_TECH",
                      "attack_technique": "ATTACK_TECH", "attack_group": "ATTACK_TECH",
                      "owasp": "CONCEPT"}.get(etype)
            if mapped == "CONCEPT":
                # OWASP 作为组织名不建实体, 避免图谱被低信息节点淹没
                continue
            _add(raw.upper() if etype in ("cve", "cwe", "capec") else raw, mapped,
                 desc=f"从文档中识别的结构化安全标识符({etype})")

    # 组件/产品
    for product in PRODUCT_LEXICON:
        if re.search(rf"\b{re.escape(product)}\b", lowered):
            _add(product, "PRODUCT", desc="文档中提及的软件组件")

    # 攻击技术 / 防御技术(中文词典; 统计词频作为提及数)
    # 在去空白文本上计数: 中文术语常被排版拆开("SQL 注入"), 逐字匹配会漏检
    compact = re.sub(r"\s+", "", lowered)
    attack_hits: list[str] = []
    for tech in ATTACK_TECH_ZH:
        occurrences = compact.count(tech.lower())
        if occurrences:
            _add(tech, "ATTACK_TECH", desc="攻击技术", times=occurrences)
            attack_hits.append(tech)
    defense_hits: list[str] = []
    for tech in DEFENSE_TECH_ZH:
        occurrences = compact.count(tech.lower())
        if occurrences:
            _add(tech, "DEFENSE", desc="防御措施", times=occurrences)
            defense_hits.append(tech)

    # 共现关系候选(严格截断证据文本; 同一 Chunk 内共现才视为有证据)
    sentence = text.strip()[:max_evidence_chars]
    for atk in attack_hits[:4]:
        for dfn in defense_hits[:4]:
            result.relations.append(ExtractedRelation(
                source_name=atk, target_name=dfn, relation_type="MITIGATED_BY",
                evidence_chunk_index=chunk_index, evidence_text=sentence,
                confidence=0.7, extraction_method="rule",
            ))

    # 结构化共现规则(与 MITIGATED_BY 同样以"同一 Chunk 共现"为证据边界, 零 LLM):
    #   CVE × CWE → BELONGS_TO_CWE;  CVE × 组件 → AFFECTS_PRODUCT;  攻击技术 × 组件 → RELATED_ATTACK
    hits_by_type: dict[str, list[str]] = {}
    for ent in entities.values():
        hits_by_type.setdefault(ent.entity_type, []).append(ent.name)
    cves = hits_by_type.get("CVE", [])[:3]
    cwes = hits_by_type.get("CWE", [])[:2]
    products = hits_by_type.get("PRODUCT", [])[:3]
    for cve in cves:
        for cwe in cwes:
            result.relations.append(ExtractedRelation(
                source_name=cve, target_name=cwe, relation_type="BELONGS_TO_CWE",
                evidence_chunk_index=chunk_index, evidence_text=sentence,
                confidence=0.75, extraction_method="rule",
            ))
        for product in products:
            result.relations.append(ExtractedRelation(
                source_name=cve, target_name=product, relation_type="AFFECTS_PRODUCT",
                evidence_chunk_index=chunk_index, evidence_text=sentence,
                confidence=0.7, extraction_method="rule",
            ))
    for atk in attack_hits[:3]:
        for product in products:
            result.relations.append(ExtractedRelation(
                source_name=atk, target_name=product, relation_type="RELATED_ATTACK",
                evidence_chunk_index=chunk_index, evidence_text=sentence,
                confidence=0.65, extraction_method="rule",
            ))
    return result


# ---------------------------------------------------------------- 证据校验

def find_evidence_span(chunk_text: str, quote: str, min_ratio: float = 0.72) -> str | None:
    """校验 LLM 声称的证据引用是否真实存在。

    匹配策略:
      1. 归一化空白后子串包含 → 返回原文切片(还原真实原文, 而非 LLM 转述);
      2. 失败则滑动窗口做相似度匹配(防 LLM 省略号/换行改写), 达到 min_ratio 视为命中;
      3. 均失败 → 返回 None(该条知识无证据, 拒绝入库)。
    """
    if not quote or len(quote.strip()) < 6:
        return None
    norm_chunk = _norm_text(chunk_text)
    norm_quote = _norm_text(quote)
    if not norm_quote:
        return None
    if norm_quote in norm_chunk:
        # 还原: 在原文中定位与归一化引文对应的连续区间
        return _recover_span(chunk_text, norm_quote)
    # 滑动窗口相似度匹配(窗口 = 引文长度 ±40%)
    window = max(int(len(norm_quote) * 0.6), 12)
    best_ratio, best_span = 0.0, None
    for start in range(0, max(len(norm_chunk) - window, 1), max(window // 3, 1)):
        seg = norm_chunk[start:start + int(len(norm_quote) * 1.2)]
        ratio = difflib.SequenceMatcher(None, seg, norm_quote).ratio()
        if ratio > best_ratio:
            best_ratio, best_span = ratio, seg
    if best_ratio >= min_ratio and best_span:
        return _recover_span(chunk_text, best_span)
    return None


def _recover_span(chunk_text: str, norm_span: str) -> str:
    """把归一化片段映射回原文区间(保留原文标点与空白)。"""
    norm_full = _norm_text(chunk_text)
    lead = norm_span[: min(len(norm_span), 24)]
    pos = norm_full.find(lead)
    if pos < 0:
        return chunk_text[: min(len(chunk_text), 240)]
    # 归一化索引 pos → 原文起点(跳过 pos 个非空白字符)
    start_orig = 0
    count = 0
    for i, ch in enumerate(chunk_text):
        if count >= pos:
            start_orig = i
            break
        if not ch.isspace():
            count += 1
    else:
        start_orig = len(chunk_text)
    # 从原文起点推进 len(norm_span) 个非空白字符
    out: list[str] = []
    n = 0
    for ch in chunk_text[start_orig:]:
        if n >= len(norm_span):
            break
        out.append(ch)
        if not ch.isspace():
            n += 1
    return "".join(out)[:600]


# ---------------------------------------------------------------- LLM 层抽取

EXTRACTION_SYSTEM_PROMPT = """你是网络安全知识图谱构建专家。从给定的文档片段中抽取结构化知识。
严格要求:
1. 只抽取文中明确陈述的知识, 不得推断文中未说的内容。
2. 每条 relation 和 fact 必须给出 evidence_quote: 原文中**逐字**的连续片段(20~120字), 不得改写。
3. entity.type 只能是: CVE, CWE, PRODUCT, ATTACK_TECH(攻击技术), DEFENSE(防御措施)。
4. relation.type 只能是: MITIGATED_BY(由…缓解), AFFECTS_PRODUCT(影响组件), BELONGS_TO_CWE(属于弱点类别), RELATED_ATTACK(与攻击技术相关)。
5. relation 的 source/target 必须是 entities 列表中出现的实体名。
6. confidence ∈ [0,1]: 1=原文直述, 0.8=明确但换述, 低于 0.6 的不要输出。
只输出 JSON 对象, 不要任何解释:
{"entities":[{"name":"...","type":"ATTACK_TECH","description":"...","aliases":["..."]}],
 "relations":[{"source":"...","target":"...","type":"MITIGATED_BY","evidence_quote":"...","confidence":0.9}],
 "facts":[{"topic":"...","statement":"...","evidence_quote":"...","confidence":0.9}]}"""


def _parse_json_block(content: str) -> dict | None:
    """解析 LLM 输出中的 JSON 对象(容忍 ```json 包裹与前后噪声)。"""
    if not content:
        return None
    text = content.strip()
    fence = re.search(r"```(?:json)?\s*(\{.*?\})\s*```", text, re.DOTALL)
    if fence:
        text = fence.group(1)
    else:
        brace = re.search(r"\{.*\}", text, re.DOTALL)
        if not brace:
            return None
        text = brace.group(0)
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        return None


def llm_extract_chunk(
    llm,
    chunk_text: str,
    chunk_index: int,
    document_name: str,
    max_retries: int = 2,
) -> tuple[ExtractionResult, bool]:
    """LLM 结构化抽取单个 Chunk(带重试与 Schema 校验)。

    返回 (抽取结果, llm_succeeded)。失败时返回空结果 + False, 调用方回退规则层。
    """
    from app.llm.base import LLMMessage

    last_error = ""
    for attempt in range(max_retries + 1):
        try:
            resp = llm.chat(
                messages=[
                    LLMMessage(role="system", content=EXTRACTION_SYSTEM_PROMPT),
                    LLMMessage(role="user", content=f"文档《{document_name}》片段:\n{chunk_text[:2400]}"),
                ],
                temperature=0.1,
                max_tokens=2400,
            )
            data = _parse_json_block(resp.content)
            if data is None:
                last_error = "JSON 解析失败"
                continue
            result = _validate_llm_output(data, chunk_text, chunk_index)
            return result, True
        except Exception as e:  # LLM 超时/限流等: 记录后重试
            last_error = str(e)[:120]
            logger.warning("LLM 抽取失败(第 %d 次): %s", attempt + 1, last_error)
    logger.warning("LLM 抽取最终失败, 回退规则层: %s", last_error)
    return ExtractionResult(), False


def _validate_llm_output(data: dict, chunk_text: str, chunk_index: int) -> ExtractionResult:
    """Schema 校验 + 证据绑定校验: 不合法条目逐条丢弃(不猜测修复)。"""
    result = ExtractionResult()
    raw_entities = data.get("entities") or []
    if not isinstance(raw_entities, list):
        raw_entities = []
    name_type: dict[str, str] = {}
    for item in raw_entities:
        if not isinstance(item, dict):
            continue
        name = str(item.get("name") or "").strip()
        etype = str(item.get("type") or "").strip().upper()
        if not name or len(name) > 120 or etype not in ENTITY_TYPES:
            continue
        if normalize_entity_name(name) not in {normalize_entity_name(k) for k in name_type}:
            name_type[name] = etype
            aliases = [str(a)[:80] for a in (item.get("aliases") or []) if str(a).strip()][:5]
            result.entities.append(ExtractedEntity(
                name=name, entity_type=etype,
                description=str(item.get("description") or "")[:400],
                aliases=aliases, confidence=_clamp(item.get("confidence"), default=0.85),
                extraction_method="llm",
            ))

    raw_relations = data.get("relations") or []
    if not isinstance(raw_relations, list):
        raw_relations = []
    known = set(name_type)
    for item in raw_relations:
        if not isinstance(item, dict):
            continue
        src = str(item.get("source") or "").strip()
        tgt = str(item.get("target") or "").strip()
        rtype = str(item.get("type") or "").strip().upper()
        if rtype not in RELATION_TYPES or not src or not tgt:
            continue
        if src not in known or tgt not in known:
            continue  # 端点必须是本次抽取的实体, 防凭空实体
        evidence = find_evidence_span(chunk_text, str(item.get("evidence_quote") or ""))
        if evidence is None:
            continue  # 无证据关系拒绝入库
        result.relations.append(ExtractedRelation(
            source_name=src, target_name=tgt, relation_type=rtype,
            evidence_chunk_index=chunk_index, evidence_text=evidence,
            confidence=_clamp(item.get("confidence"), default=0.8),
            extraction_method="llm",
        ))

    raw_facts = data.get("facts") or []
    if not isinstance(raw_facts, list):
        raw_facts = []
    for item in raw_facts:
        if not isinstance(item, dict):
            continue
        topic = str(item.get("topic") or "").strip()
        statement = str(item.get("statement") or "").strip()
        if not topic or not statement or len(statement) > 500 or topic not in known:
            continue
        evidence = find_evidence_span(chunk_text, str(item.get("evidence_quote") or ""))
        if evidence is None:
            continue
        result.facts.append(ExtractedFact(
            topic=topic, statement=statement,
            evidence_chunk_index=chunk_index, evidence_text=evidence,
            confidence=_clamp(item.get("confidence"), default=0.8), source="llm",
        ))
    return result


def _clamp(value, default: float = 0.8) -> float:
    try:
        v = float(value)
    except (TypeError, ValueError):
        return default
    return min(max(v, 0.0), 1.0)


# ---------------------------------------------------------------- 聚合

def merge_results(results: list[ExtractionResult]) -> ExtractionResult:
    """跨 Chunk 聚合: 实体按 (type, normalized) 去重合并提及数; 关系/事实按证据去重。"""
    merged = ExtractionResult()
    entity_index: dict[str, int] = {}
    rel_seen: set[tuple] = set()
    fact_seen: set[tuple] = set()
    for res in results:
        for e in res.entities:
            key = f"{e.entity_type}:{normalize_entity_name(e.name)}"
            if key in entity_index:
                existing = merged.entities[entity_index[key]]
                existing.mention_count += e.mention_count
                if not existing.description and e.description:
                    existing.description = e.description
                for alias in e.aliases:
                    if alias not in existing.aliases and len(existing.aliases) < 8:
                        existing.aliases.append(alias)
            else:
                entity_index[key] = len(merged.entities)
                merged.entities.append(e)
        for r in res.relations:
            key = (normalize_entity_name(r.source_name), normalize_entity_name(r.target_name), r.relation_type)
            if key in rel_seen:
                continue
            rel_seen.add(key)
            merged.relations.append(r)
        for f in res.facts:
            key = (normalize_entity_name(f.topic), _norm_text(f.statement)[:80])
            if key in fact_seen:
                continue
            fact_seen.add(key)
            merged.facts.append(f)
    return merged
