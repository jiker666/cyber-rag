"""图检索: 查询实体提取 → Java 内部 API 邻域查询 → 关系事实文本化 → RAG 证据融合。

安全约束:
  - 访问上限(max_nodes)与深度上限(≤2), 防"关联爆炸";
  - 超时/失败整体降级为跳过(不阻塞主管线), 日志留痕;
  - 关系事实必须携带证据文本与置信度, 不把"共现"当作"因果"。
"""
import logging
import re
import time
from dataclasses import dataclass, field

from app.core.java_client import get_java_client
from app.rag.analyzer import QueryAnalysis
from app.rag.retriever import RetrievedChunk

logger = logging.getLogger("cyber-rag.graph")

# 图事实进入上下文的数量上限(独立于文档 chunk 预算)
MAX_GRAPH_FACTS = 6
# 关系事实置信度下限(低于则不进入证据)
MIN_RELATION_CONFIDENCE = 0.55

RELATION_LABELS_ZH = {
    "BELONGS_TO_CWE": "属于弱点类别",
    "AFFECTS_PRODUCT": "影响组件",
    "DESCRIBED_BY": "被文档描述",
    "RELATED_ATTACK": "与攻击技术相关",
    "MITIGATED_BY": "可由措施缓解",
    "EXTRACTED_FROM": "来源于",
}


@dataclass
class GraphEvidence:
    """一条可用于 RAG 上下文的图谱关系事实。"""

    source_name: str
    source_type: str
    target_name: str
    target_type: str
    relation_type: str
    evidence_text: str
    confidence: float
    document_id: int | None = None

    def to_fact_sentence(self) -> str:
        label = RELATION_LABELS_ZH.get(self.relation_type, self.relation_type)
        return f"{self.source_name} {label} {self.target_name}(置信度 {self.confidence:.2f})"

    def to_chunk(self, kb_id: int, seq: int) -> RetrievedChunk:
        """图事实 → RetrievedChunk(与文档证据统一编号, 支撑 [n] 引用)。"""
        return RetrievedChunk(
            content=f"{self.to_fact_sentence()}\n证据: {self.evidence_text[:240]}",
            document_id=self.document_id or 0,
            document_name=f"图谱: {self.source_name} → {self.target_name}",
            knowledge_base_id=kb_id,
            chunk_index=seq,
            source=f"knowledge-graph:{self.source_name}",
            page=None,
            score=self.confidence,
            match_type="graph",
            entity_matched=True,
            origin="graph",
        )


@dataclass
class GraphRetrievalResult:
    facts: list[GraphEvidence] = field(default_factory=list)
    entity_count: int = 0
    relation_count: int = 0
    duration_ms: int = 0
    truncated: bool = False
    error: str | None = None

    def to_chunks(self, kb_id: int) -> list[RetrievedChunk]:
        return [f.to_chunk(kb_id, i) for i, f in enumerate(self.facts)]


def extract_query_entities(analysis: QueryAnalysis) -> list[str]:
    """从查询分析提取图检索种子实体: 精确编号优先, 词典实体次之。"""
    seeds: list[str] = []
    seeds.extend(analysis.exact_identifiers or [])
    for ent in analysis.security_entities or []:
        if ent not in seeds and len(ent) >= 2:
            seeds.append(ent)
    return seeds[:8]


def normalize_for_match(name: str) -> str:
    return re.sub(r"\s+", "", (name or "").strip()).lower()


def graph_expand(
    knowledge_base_ids: list[int],
    analysis: QueryAnalysis,
    max_facts: int = MAX_GRAPH_FACTS,
) -> GraphRetrievalResult:
    """执行一次图邻域扩展(含全部降级路径)。"""
    start = time.perf_counter()
    result = GraphRetrievalResult()
    seeds = extract_query_entities(analysis)
    if not seeds:
        result.duration_ms = int((time.perf_counter() - start) * 1000)
        return result
    client = get_java_client()
    if not client.enabled:
        result.error = "java_internal_url 未配置, 图增强不可用"
        result.duration_ms = int((time.perf_counter() - start) * 1000)
        return result
    data = client.graph_lookup(knowledge_base_ids, seeds, depth=1, max_nodes=80)
    if data is None:
        result.error = "图谱查询失败(已降级)"
        result.duration_ms = int((time.perf_counter() - start) * 1000)
        return result

    entities: dict[int, dict] = {}
    for e in data.get("entities") or []:
        try:
            entities[int(e["id"])] = e
        except (KeyError, TypeError, ValueError):
            continue
    result.entity_count = len(entities)
    result.truncated = bool(data.get("truncated"))

    seen: set[tuple[str, str, str]] = set()
    for rel in data.get("relations") or []:
        try:
            src = entities.get(int(rel["sourceId"])) or {}
            tgt = entities.get(int(rel["targetId"])) or {}
        except (KeyError, TypeError, ValueError):
            continue
        sname, tname = str(src.get("name", "")), str(tgt.get("name", ""))
        rtype = str(rel.get("type", ""))
        if not sname or not tname or not rtype:
            continue
        key = (normalize_for_match(sname), normalize_for_match(tname), rtype)
        if key in seen:
            continue  # 关系证据去重(同名关系多证据只取置信度最高的一条在下述排序中体现)
        seen.add(key)
        confidence = float(rel.get("confidence", 0.0) or 0.0)
        if confidence < MIN_RELATION_CONFIDENCE:
            continue
        evidence = str(rel.get("evidence_text") or rel.get("evidenceText") or "")
        result.facts.append(GraphEvidence(
            source_name=sname, source_type=str(src.get("type", "")),
            target_name=tname, target_type=str(tgt.get("type", "")),
            relation_type=rtype, evidence_text=evidence,
            confidence=confidence,
            document_id=rel.get("evidence_document_id") or rel.get("evidenceDocumentId"),
        ))
    # 置信度优先, 截断到 max_facts
    result.facts.sort(key=lambda f: f.confidence, reverse=True)
    result.relation_count = len(result.facts)
    result.facts = result.facts[:max_facts]
    result.duration_ms = int((time.perf_counter() - start) * 1000)
    logger.info(
        "图扩展完成: seeds=%d, entities=%d, facts=%d, %dms%s",
        len(seeds), result.entity_count, len(result.facts), result.duration_ms,
        "(截断)" if result.truncated else "",
    )
    return result
