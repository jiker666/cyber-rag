package com.cyberrag.service;

import com.cyberrag.BaseTest;
import com.cyberrag.common.exception.BusinessException;
import com.cyberrag.entity.GraphEntity;
import com.cyberrag.entity.GraphRelation;
import com.cyberrag.mapper.GraphEntityMapper;
import com.cyberrag.mapper.GraphRelationMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 知识图谱服务测试: 实体去重合并 / 无证据关系拒绝 / 有限深度遍历 / 示例导入防混淆。
 *
 * H2 为类级共享库, 每个用例使用独立知识库 ID 隔离数据。
 */
class GraphServiceTest extends BaseTest {

    @Autowired
    private GraphService graphService;
    @Autowired
    private GraphEntityMapper entityMapper;
    @Autowired
    private GraphRelationMapper relationMapper;

    /** 独立知识库 ID 序列(避开种子数据 1/2) */
    private static final AtomicLong KB_SEQ = new AtomicLong(1000);

    private long newKb() {
        return KB_SEQ.getAndIncrement();
    }

    private List<Map<String, Object>> sampleEntities() {
        return List.of(
                Map.of("name", "CVE-2021-44228", "type", "CVE",
                        "description", "Log4Shell", "mentionCount", 3, "confidence", 0.98),
                Map.of("name", "log4j", "type", "PRODUCT",
                        "description", "日志组件", "mentionCount", 2, "confidence", 0.95),
                Map.of("name", "JNDI注入", "type", "ATTACK_TECH",
                        "description", "攻击技术", "mentionCount", 1, "confidence", 0.9));
    }

    @Test
    void upsert_creates_entities_and_evidence_bound_relations() {
        long kb = newKb();
        Map<String, Object> created = graphService.upsertFromCompile(kb, sampleEntities(), List.of(Map.of(
                "source", "CVE-2021-44228", "target", "log4j", "type", "AFFECTS_PRODUCT",
                "evidenceText", "CVE-2021-44228 影响 log4j-core 全版本",
                "evidenceDocumentId", 7, "confidence", 0.96)), 7L);
        assertEquals(3, ((Number) created.get("entitiesCreated")).intValue());
        assertEquals(1, ((Number) created.get("relationsCreated")).intValue());

        List<GraphRelation> relations = relationMapper.selectList(
                new LambdaQueryWrapper<GraphRelation>().eq(GraphRelation::getKnowledgeBaseId, kb));
        assertEquals(1, relations.size());
        assertEquals(7L, relations.get(0).getEvidenceDocumentId());
        assertNotNull(relations.get(0).getEvidenceText());
    }

    @Test
    void upsert_rejects_relation_without_evidence() {
        long kb = newKb();
        Map<String, Object> created = graphService.upsertFromCompile(kb, sampleEntities(), List.of(Map.of(
                "source", "CVE-2021-44228", "target", "log4j", "type", "AFFECTS_PRODUCT",
                // 无 evidenceText: 防污染约束, 拒绝入库
                "confidence", 0.9)), 7L);
        assertEquals(3, ((Number) created.get("entitiesCreated")).intValue());
        assertEquals(0, ((Number) created.get("relationsCreated")).intValue());
        assertEquals(0L, relationMapper.selectCount(new LambdaQueryWrapper<GraphRelation>()
                .eq(GraphRelation::getKnowledgeBaseId, kb)));
    }

    @Test
    void upsert_rejects_relation_with_unknown_endpoint() {
        long kb = newKb();
        graphService.upsertFromCompile(kb, sampleEntities(), List.of(), 7L);
        Map<String, Object> created = graphService.upsertFromCompile(kb, List.of(), List.of(Map.of(
                "source", "不存在的实体", "target", "log4j", "type", "AFFECTS_PRODUCT",
                "evidenceText", "端点未解析的孤立关系", "confidence", 0.9)), 7L);
        assertEquals(0, ((Number) created.get("relationsCreated")).intValue());
    }

    @Test
    void upsert_dedupes_entities_and_merges_mentions() {
        long kb = newKb();
        graphService.upsertFromCompile(kb, sampleEntities(), List.of(), 7L);
        // 同名同类型实体二次入库: 归一化去重, 提及数累加, 置信度加权平均
        Map<String, Object> again = graphService.upsertFromCompile(kb, List.of(
                Map.of("name", "log4j", "type", "PRODUCT", "mentionCount", 3,
                        "confidence", 0.8)), List.of(), 8L);
        assertEquals(0, ((Number) again.get("entitiesCreated")).intValue());
        assertEquals(1L, entityMapper.selectCount(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKnowledgeBaseId, kb)
                .eq(GraphEntity::getNormalizedName, "log4j")));
        GraphEntity merged = entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKnowledgeBaseId, kb)
                .eq(GraphEntity::getNormalizedName, "log4j")).get(0);
        assertEquals(5, merged.getMentionCount());
        // (2*0.95 + 3*0.80) / 5 = 0.860
        assertEquals(new BigDecimal("0.860"), merged.getAvgConfidence());

        // 大小写/空白差异归一到同一实体
        Map<String, Object> cased = graphService.upsertFromCompile(kb, List.of(
                Map.of("name", "  Log4J ", "type", "PRODUCT", "mentionCount", 1,
                        "confidence", 0.9)), List.of(), 9L);
        assertEquals(0, ((Number) cased.get("entitiesCreated")).intValue());
    }

    @Test
    void upsert_updates_relation_when_higher_confidence() {
        long kb = newKb();
        List<Map<String, Object>> entities = sampleEntities();
        Map<String, Object> rel = Map.of(
                "source", "CVE-2021-44228", "target", "log4j", "type", "AFFECTS_PRODUCT",
                "evidenceText", "初始证据", "evidenceDocumentId", 7, "confidence", 0.7);
        graphService.upsertFromCompile(kb, entities, List.of(rel), 7L);
        // 同关系更高置信度证据 → 更新而非重复创建
        Map<String, Object> higher = Map.of(
                "source", "CVE-2021-44228", "target", "log4j", "type", "AFFECTS_PRODUCT",
                "evidenceText", "更高置信度证据", "evidenceDocumentId", 7, "confidence", 0.95);
        Map<String, Object> result = graphService.upsertFromCompile(kb, List.of(), List.of(higher), 7L);
        assertEquals(0, ((Number) result.get("relationsCreated")).intValue());
        List<GraphRelation> relations = relationMapper.selectList(
                new LambdaQueryWrapper<GraphRelation>().eq(GraphRelation::getKnowledgeBaseId, kb));
        assertEquals(1, relations.size());
        assertEquals(0, new BigDecimal("0.950").compareTo(relations.get(0).getConfidence()));
        assertEquals("更高置信度证据", relations.get(0).getEvidenceText());
    }

    @Test
    void lookup_traverses_bounded_neighborhood() {
        long kb = newKb();
        graphService.importSample(kb, 1L, false);
        Map<String, Object> result = graphService.lookup(List.of(kb), List.of("CVE-2021-44228"), 2, 60);
        List<Map<String, Object>> entities = (List<Map<String, Object>>) result.get("entities");
        List<Map<String, Object>> relations = (List<Map<String, Object>>) result.get("relations");
        assertTrue(entities.size() >= 3);
        assertTrue(relations.stream().anyMatch(r -> "AFFECTS_PRODUCT".equals(r.get("type"))));
        // 返回体携带证据字段(图增强检索引用展示)
        assertTrue(relations.stream().allMatch(r -> r.get("evidence_text") != null));
        assertEquals(Boolean.FALSE, result.get("truncated"));
    }

    @Test
    void lookup_empty_inputs_return_empty_not_error() {
        Map<String, Object> noKb = graphService.lookup(List.of(), List.of("x"), 1, 10);
        assertTrue(((List<?>) noKb.get("entities")).isEmpty());
        Map<String, Object> noSeed = graphService.lookup(List.of(1L), List.of(), 1, 10);
        assertTrue(((List<?>) noSeed.get("entities")).isEmpty());
    }

    @Test
    void overview_defaults_to_top_mention_seed() {
        long kb = newKb();
        graphService.importSample(kb, 1L, false);
        Map<String, Object> result = graphService.overview(kb, null, 2, 60);
        assertNotNull(result.get("focus"));
        assertNotNull(result.get("stats"));
        assertTrue(((Number) ((Map<String, Object>) result.get("stats")).get("entityCount")).intValue() >= 7);
    }

    @Test
    void importSample_guards_against_mixing_real_data() {
        long kb = newKb();
        graphService.upsertFromCompile(kb, sampleEntities(), List.of(), 7L);
        BusinessException e = assertThrows(BusinessException.class,
                () -> graphService.importSample(kb, 1L, false));
        assertTrue(e.getMessage().contains("示例数据仅在空图谱导入"));
        // force 同样拒绝: 防止示例数据覆盖真实抽取结果
        BusinessException forced = assertThrows(BusinessException.class,
                () -> graphService.importSample(kb, 1L, true));
        assertTrue(forced.getMessage().contains("示例数据仅在空图谱导入"));
    }

    @Test
    void importSample_marks_evidence_as_sample() {
        long kb = newKb();
        Map<String, Object> result = graphService.importSample(kb, 1L, false);
        assertEquals(7, ((Number) result.get("entitiesCreated")).intValue());
        assertEquals(6, ((Number) result.get("relationsCreated")).intValue());
        assertEquals(Boolean.TRUE, result.get("sample"));
        List<GraphRelation> relations = relationMapper.selectList(
                new LambdaQueryWrapper<GraphRelation>().eq(GraphRelation::getKnowledgeBaseId, kb));
        assertTrue(relations.stream().allMatch(r -> "sample_import".equals(r.getExtractionMethod())));
        assertTrue(relations.stream().anyMatch(r ->
                new BigDecimal("0.400").compareTo(r.getConfidence()) == 0));
    }

    @Test
    void entityDetail_returns_neighbors_with_names() {
        long kb = newKb();
        graphService.importSample(kb, 1L, false);
        GraphEntity cve = entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKnowledgeBaseId, kb)
                .eq(GraphEntity::getNormalizedName, "cve-2021-44228")).get(0);
        Map<String, Object> detail = graphService.entityDetail(kb, cve.getId());
        List<Map<String, Object>> edges = (List<Map<String, Object>>) detail.get("relations");
        assertEquals(3, edges.size());
        assertTrue(edges.stream().noneMatch(e2 -> "?".equals(e2.get("sourceName"))
                || "?".equals(e2.get("targetName"))));
        // 跨知识库实体不可见
        GraphEntity other = new GraphEntity();
        other.setKnowledgeBaseId(kb + 500);
        other.setEntityType("CVE");
        other.setName("X");
        other.setNormalizedName("x");
        entityMapper.insert(other);
        assertThrows(BusinessException.class, () -> graphService.entityDetail(kb, other.getId()));
    }

    @Test
    void deleteByKnowledgeBase_clears_kb_only() {
        long kbA = newKb();
        long kbB = newKb();
        graphService.importSample(kbA, 1L, false);
        graphService.importSample(kbB, 1L, false);
        int removed = graphService.deleteByKnowledgeBase(kbA);
        assertEquals(13, removed);
        assertEquals(0L, entityMapper.selectCount(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKnowledgeBaseId, kbA)));
        assertEquals(7L, entityMapper.selectCount(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKnowledgeBaseId, kbB)));
    }
}
