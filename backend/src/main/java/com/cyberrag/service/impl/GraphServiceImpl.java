package com.cyberrag.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cyberrag.common.exception.BusinessException;
import com.cyberrag.entity.GraphEntity;
import com.cyberrag.entity.GraphRelation;
import com.cyberrag.mapper.GraphEntityMapper;
import com.cyberrag.mapper.GraphRelationMapper;
import com.cyberrag.service.AuditService;
import com.cyberrag.service.GraphService;
import com.cyberrag.util.JsonUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import org.springframework.dao.DuplicateKeyException;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 知识图谱实现: MySQL 关系表存储, 有限深度 BFS 遍历(访问上限/时间预算/截断标记)。
 *
 * 防污染: 关系入库必须携带证据文本(evidenceText 为空的关系直接拒绝);
 * 实体按 (kb, type, normalizedName) 去重合并, 提及数累加。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GraphServiceImpl implements GraphService {

    private final GraphEntityMapper entityMapper;
    private final GraphRelationMapper relationMapper;
    private final AuditService auditService;

    /** 遍历硬上限(防御性: 即使调用方传大值也不超过) */
    private static final int MAX_DEPTH = 2;
    private static final int MAX_NODES = 200;
    /** 遍历时间预算(ms): 超时立即返回已收集结果并标记 truncated */
    private static final long TRAVERSAL_BUDGET_MS = 1_500;

    // ------------------------------------------------------------------
    // 实体/关系入库(知识编译产物)
    // ------------------------------------------------------------------

    @Override
    @Transactional
    public Map<String, Object> upsertFromCompile(long knowledgeBaseId,
                                                 List<Map<String, Object>> entities,
                                                 List<Map<String, Object>> relations,
                                                 Long sourceDocumentId) {
        Map<String, Integer> created = new HashMap<>();
        created.put("entitiesCreated", 0);
        created.put("relationsCreated", 0);
        if ((entities == null || entities.isEmpty()) && (relations == null || relations.isEmpty())) {
            return new LinkedHashMap<>(created);
        }
        // 实体: (type, normalizedName) 去重合并
        for (Map<String, Object> item : safeList(entities)) {
            String name = str(item.get("name"));
            String type = upper(item.get("type"));
            if (name.isBlank() || type.isBlank()) {
                continue;
            }
            String normalized = normalize(name);
            GraphEntity existing = entityMapper.selectOne(new LambdaQueryWrapper<GraphEntity>()
                    .eq(GraphEntity::getKnowledgeBaseId, knowledgeBaseId)
                    .eq(GraphEntity::getEntityType, type)
                    .eq(GraphEntity::getNormalizedName, normalized)
                    .last("LIMIT 1"));
            int mentions = intVal(item.get("mentionCount"), 1);
            BigDecimal confidence = decVal(item.get("confidence"), "0.85");
            if (existing == null) {
                GraphEntity entity = new GraphEntity();
                entity.setKnowledgeBaseId(knowledgeBaseId);
                entity.setEntityType(type);
                entity.setName(name);
                entity.setNormalizedName(normalized);
                entity.setDescription(str(item.get("description")));
                entity.setAliases(toJsonOrNull(item.get("aliases")));
                entity.setMentionCount(mentions);
                entity.setAvgConfidence(confidence);
                entity.setReviewStatus("PENDING");
                try {
                    entityMapper.insert(entity);
                    created.merge("entitiesCreated", 1, Integer::sum);
                } catch (DuplicateKeyException race) {
                    // 并发编译竞态: 同库另一任务已插入同键实体 → 重查合并(提及计数不丢失)
                    GraphEntity winner = entityMapper.selectOne(new LambdaQueryWrapper<GraphEntity>()
                            .eq(GraphEntity::getKnowledgeBaseId, knowledgeBaseId)
                            .eq(GraphEntity::getEntityType, type)
                            .eq(GraphEntity::getNormalizedName, normalized)
                            .last("LIMIT 1"));
                    if (winner != null) {
                        mergeEntityMentions(winner, mentions, confidence, str(item.get("description")));
                    }
                }
            } else {
                mergeEntityMentions(existing, mentions, confidence, str(item.get("description")));
            }
        }

        // 关系: 端点必须已解析为实体, 证据文本必填(无证据拒绝入库)
        for (Map<String, Object> item : safeList(relations)) {
            String source = str(item.get("source"));
            String target = str(item.get("target"));
            String type = upper(item.get("type"));
            String evidence = str(item.get("evidenceText"));
            if (source.isBlank() || target.isBlank() || type.isBlank() || evidence.isBlank()) {
                continue; // 防污染: 无证据关系拒绝入库
            }
            Long sourceId = resolveEntityId(knowledgeBaseId, source);
            Long targetId = resolveEntityId(knowledgeBaseId, target);
            if (sourceId == null || targetId == null) {
                continue;
            }
            Long evidenceDocId = item.get("evidenceDocumentId") != null
                    ? longVal(item.get("evidenceDocumentId"), sourceDocumentId)
                    : sourceDocumentId;
            if (evidenceDocId == null) {
                continue;
            }
            GraphRelation existing = relationMapper.selectOne(new LambdaQueryWrapper<GraphRelation>()
                    .eq(GraphRelation::getSourceEntityId, sourceId)
                    .eq(GraphRelation::getTargetEntityId, targetId)
                    .eq(GraphRelation::getRelationType, type)
                    .eq(GraphRelation::getEvidenceDocumentId, evidenceDocId)
                    .last("LIMIT 1"));
            BigDecimal confidence = decVal(item.get("confidence"), "0.80");
            if (existing == null) {
                GraphRelation relation = new GraphRelation();
                relation.setKnowledgeBaseId(knowledgeBaseId);
                relation.setSourceEntityId(sourceId);
                relation.setTargetEntityId(targetId);
                relation.setRelationType(type);
                relation.setEvidenceDocumentId(evidenceDocId);
                relation.setEvidenceChunkIndex(intVal(item.get("evidenceChunkIndex"), 0));
                relation.setEvidenceText(evidence.length() > 1000 ? evidence.substring(0, 1000) : evidence);
                relation.setExtractionMethod(StringUtils.hasText(str(item.get("method"))) ? str(item.get("method")) : "rule");
                relation.setConfidence(confidence);
                relation.setReviewed(0);
                try {
                    relationMapper.insert(relation);
                    created.merge("relationsCreated", 1, Integer::sum);
                } catch (DuplicateKeyException race) {
                    // 并发编译竞态: 同库另一任务已插入同键关系 → 重查并按置信度更新
                    GraphRelation winner = relationMapper.selectOne(new LambdaQueryWrapper<GraphRelation>()
                            .eq(GraphRelation::getSourceEntityId, sourceId)
                            .eq(GraphRelation::getTargetEntityId, targetId)
                            .eq(GraphRelation::getRelationType, type)
                            .eq(GraphRelation::getEvidenceDocumentId, evidenceDocId)
                            .last("LIMIT 1"));
                    if (winner != null && confidence.compareTo(winner.getConfidence()) > 0) {
                        winner.setConfidence(confidence);
                        winner.setEvidenceText(evidence.length() > 1000 ? evidence.substring(0, 1000) : evidence);
                        relationMapper.updateById(winner);
                    }
                }
            } else if (confidence.compareTo(existing.getConfidence()) > 0) {
                // 同一关系更高置信度证据: 更新置信度与证据
                existing.setConfidence(confidence);
                existing.setEvidenceText(evidence.length() > 1000 ? evidence.substring(0, 1000) : evidence);
                relationMapper.updateById(existing);
            }
        }
        log.info("图谱入库完成: kb={}, entitiesCreated={}, relationsCreated={}",
                knowledgeBaseId, created.get("entitiesCreated"), created.get("relationsCreated"));
        return new LinkedHashMap<>(created);
    }

    /** 已存在实体的提及合并: 提及数累加 + 置信度按提及数加权滚动平均。 */
    private void mergeEntityMentions(GraphEntity entity, int mentions, BigDecimal confidence, String description) {
        entity.setMentionCount(entity.getMentionCount() + mentions);
        int total = entity.getMentionCount();
        BigDecimal weighted = entity.getAvgConfidence()
                .multiply(BigDecimal.valueOf(total - mentions))
                .add(confidence.multiply(BigDecimal.valueOf(mentions)))
                .divide(BigDecimal.valueOf(Math.max(total, 1)), 3, RoundingMode.HALF_UP);
        entity.setAvgConfidence(weighted);
        if (!StringUtils.hasText(entity.getDescription()) && StringUtils.hasText(description)) {
            entity.setDescription(description);
        }
        entityMapper.updateById(entity);
    }

    /** 关系端点名 → 实体 ID(按归一化名在库内解析; 端点不存在的直接跳过, 防凭空实体)。 */
    private Long resolveEntityId(long kbId, String name) {
        return entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                        .eq(GraphEntity::getKnowledgeBaseId, kbId)
                        .eq(GraphEntity::getNormalizedName, normalize(name))
                        .last("LIMIT 2"))
                .stream().findFirst().map(GraphEntity::getId).orElse(null);
    }

    // ------------------------------------------------------------------
    // 邻域查询(内部 API)与可视化
    // ------------------------------------------------------------------

    @Override
    public Map<String, Object> lookup(List<Long> knowledgeBaseIds, List<String> entityNames,
                                      int depth, int maxNodes) {
        return traverse(knowledgeBaseIds, entityNames, depth, maxNodes);
    }

    @Override
    public Map<String, Object> overview(long knowledgeBaseId, String focus, int depth, int maxNodes) {
        List<String> seeds = new ArrayList<>();
        if (StringUtils.hasText(focus)) {
            seeds.add(focus);
        } else {
            // 无焦点: 取提及数最高的实体作为种子(图谱核心节点)
            entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                            .eq(GraphEntity::getKnowledgeBaseId, knowledgeBaseId)
                            .orderByDesc(GraphEntity::getMentionCount)
                            .last("LIMIT 3"))
                    .forEach(e -> seeds.add(e.getName()));
        }
        Map<String, Object> result = traverse(List.of(knowledgeBaseId), seeds, depth, maxNodes);
        Map<String, Object> stats = stats(knowledgeBaseId);
        result.put("stats", stats);
        result.put("focus", StringUtils.hasText(focus) ? focus : (seeds.isEmpty() ? null : seeds.get(0)));
        return result;
    }

    /**
     * 有限深度 BFS: 从种子实体出发逐层扩展, 受访问上限与时间预算约束。
     */
    private Map<String, Object> traverse(List<Long> kbIds, List<String> entityNames,
                                         int depth, int maxNodes) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<Map<String, Object>> outEntities = new ArrayList<>();
        List<Map<String, Object>> outRelations = new ArrayList<>();
        result.put("entities", outEntities);
        result.put("relations", outRelations);
        result.put("truncated", false);
        if (kbIds == null || kbIds.isEmpty() || entityNames == null || entityNames.isEmpty()) {
            return result;
        }
        int effectiveDepth = Math.max(1, Math.min(depth, MAX_DEPTH));
        int nodeCap = Math.max(1, Math.min(maxNodes, MAX_NODES));
        long deadline = System.currentTimeMillis() + TRAVERSAL_BUDGET_MS;
        boolean truncated = false;

        // 种子层: 归一化名匹配
        Set<Long> visited = new LinkedHashSet<>();
        Set<String> seedNorms = new LinkedHashSet<>();
        for (String name : entityNames) {
            if (StringUtils.hasText(name) && name.length() <= 255) {
                seedNorms.add(normalize(name));
            }
        }
        if (seedNorms.isEmpty()) {
            return result;
        }
        List<GraphEntity> frontier = entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                .in(GraphEntity::getKnowledgeBaseId, kbIds)
                .in(GraphEntity::getNormalizedName, seedNorms)
                .last("LIMIT " + nodeCap));
        if (frontier.isEmpty()) {
            return result;
        }

        for (int d = 0; d < effectiveDepth && !frontier.isEmpty(); d++) {
            if (System.currentTimeMillis() > deadline) {
                truncated = true;
                break;
            }
            List<Long> frontierIds = frontier.stream().map(GraphEntity::getId).toList();
            // 本层实体全部纳入结果
            for (GraphEntity entity : frontier) {
                if (visited.contains(entity.getId())) {
                    continue;
                }
                if (visited.size() >= nodeCap) {
                    truncated = true;
                    break;
                }
                visited.add(entity.getId());
                outEntities.add(entityBrief(entity));
            }
            // 相邻关系(出边+入边)
            if (visited.size() >= nodeCap || System.currentTimeMillis() > deadline) {
                if (System.currentTimeMillis() > deadline) {
                    truncated = true;
                }
                if (visited.size() >= nodeCap) {
                    truncated = true;
                    break;
                }
            }
            List<GraphRelation> edges = relationMapper.selectList(new LambdaQueryWrapper<GraphRelation>()
                    .in(GraphRelation::getKnowledgeBaseId, kbIds)
                    .and(w -> w.in(GraphRelation::getSourceEntityId, frontierIds)
                            .or().in(GraphRelation::getTargetEntityId, frontierIds))
                    .last("LIMIT 500"));
            Set<Long> nextLayerIds = new LinkedHashSet<>();
            for (GraphRelation edge : edges) {
                boolean sourceKnown = visited.contains(edge.getSourceEntityId())
                        || frontierIds.contains(edge.getSourceEntityId());
                boolean targetKnown = visited.contains(edge.getTargetEntityId())
                        || frontierIds.contains(edge.getTargetEntityId());
                if (!sourceKnown || !targetKnown) {
                    // 至少一端未收录 → 对端进入下一层
                    if (!visited.contains(edge.getSourceEntityId()) && !frontierIds.contains(edge.getSourceEntityId())) {
                        nextLayerIds.add(edge.getSourceEntityId());
                    }
                    if (!visited.contains(edge.getTargetEntityId()) && !frontierIds.contains(edge.getTargetEntityId())) {
                        nextLayerIds.add(edge.getTargetEntityId());
                    }
                }
                if (visited.contains(edge.getSourceEntityId()) && visited.contains(edge.getTargetEntityId())) {
                    outRelations.add(relationBrief(edge));
                }
            }
            if (nextLayerIds.isEmpty() || visited.size() >= nodeCap) {
                break;
            }
            // 下一层实体(受剩余容量约束)
            int remaining = nodeCap - visited.size();
            if (remaining <= 0) {
                truncated = true;
                break;
            }
            frontier = entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                    .in(GraphEntity::getId, nextLayerIds.stream().limit(remaining).toList()));
        }
        result.put("truncated", truncated);
        return result;
    }

    private Map<String, Object> entityBrief(GraphEntity entity) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", entity.getId());
        m.put("name", entity.getName());
        m.put("type", entity.getEntityType());
        m.put("mentionCount", entity.getMentionCount());
        return m;
    }

    private Map<String, Object> relationBrief(GraphRelation edge) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sourceId", edge.getSourceEntityId());
        m.put("targetId", edge.getTargetEntityId());
        m.put("type", edge.getRelationType());
        m.put("confidence", edge.getConfidence());
        m.put("evidence_text", edge.getEvidenceText());
        m.put("evidence_document_id", edge.getEvidenceDocumentId());
        return m;
    }

    // ------------------------------------------------------------------
    // 统计与查询
    // ------------------------------------------------------------------

    @Override
    public Map<String, Object> stats(long knowledgeBaseId) {
        Map<String, Object> stats = new LinkedHashMap<>();
        Long entityCount = entityMapper.selectCount(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKnowledgeBaseId, knowledgeBaseId));
        Long relationCount = relationMapper.selectCount(new LambdaQueryWrapper<GraphRelation>()
                .eq(GraphRelation::getKnowledgeBaseId, knowledgeBaseId));
        stats.put("entityCount", entityCount);
        stats.put("relationCount", relationCount);
        Map<String, Long> byType = new LinkedHashMap<>();
        entityMapper.selectList(new LambdaQueryWrapper<GraphEntity>()
                        .eq(GraphEntity::getKnowledgeBaseId, knowledgeBaseId)
                        .select(GraphEntity::getEntityType))
                .forEach(e -> byType.merge(e.getEntityType(), 1L, Long::sum));
        stats.put("byType", byType);
        return stats;
    }

    @Override
    public IPage<GraphEntity> pageEntities(long page, long size, long knowledgeBaseId,
                                           String keyword, String entityType) {
        LambdaQueryWrapper<GraphEntity> wrapper = new LambdaQueryWrapper<>();
        if (knowledgeBaseId > 0) {
            wrapper.eq(GraphEntity::getKnowledgeBaseId, knowledgeBaseId);
        }
        if (StringUtils.hasText(keyword)) {
            wrapper.like(GraphEntity::getName, keyword);
        }
        if (StringUtils.hasText(entityType)) {
            wrapper.eq(GraphEntity::getEntityType, entityType.toUpperCase());
        }
        wrapper.orderByDesc(GraphEntity::getMentionCount);
        return entityMapper.selectPage(new Page<>(page, size), wrapper);
    }

    @Override
    public Map<String, Object> entityDetail(long knowledgeBaseId, long entityId) {
        GraphEntity entity = entityMapper.selectById(entityId);
        if (entity == null || entity.getKnowledgeBaseId() != knowledgeBaseId) {
            throw new BusinessException(404, "实体不存在");
        }
        List<GraphRelation> relations = relationMapper.selectList(new LambdaQueryWrapper<GraphRelation>()
                .eq(GraphRelation::getKnowledgeBaseId, knowledgeBaseId)
                .and(w -> w.eq(GraphRelation::getSourceEntityId, entityId)
                        .or().eq(GraphRelation::getTargetEntityId, entityId)));
        Set<Long> neighborIds = new LinkedHashSet<>();
        relations.forEach(r -> {
            neighborIds.add(r.getSourceEntityId());
            neighborIds.add(r.getTargetEntityId());
        });
        Map<Long, String> nameById = new HashMap<>();
        if (!neighborIds.isEmpty()) {
            entityMapper.selectBatchIds(neighborIds).forEach(e -> nameById.put(e.getId(), e.getName()));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("entity", entity);
        List<Map<String, Object>> edges = new ArrayList<>();
        for (GraphRelation r : relations) {
            Map<String, Object> edge = new LinkedHashMap<>();
            edge.put("id", r.getId());
            edge.put("sourceId", r.getSourceEntityId());
            edge.put("sourceName", nameById.getOrDefault(r.getSourceEntityId(), "?"));
            edge.put("targetId", r.getTargetEntityId());
            edge.put("targetName", nameById.getOrDefault(r.getTargetEntityId(), "?"));
            edge.put("type", r.getRelationType());
            edge.put("confidence", r.getConfidence());
            edge.put("evidenceText", r.getEvidenceText());
            edge.put("evidenceDocumentId", r.getEvidenceDocumentId());
            edges.add(edge);
        }
        result.put("relations", edges);
        return result;
    }

    // ------------------------------------------------------------------
    // 示例数据 / 清空
    // ------------------------------------------------------------------

    @Override
    @Transactional
    public Map<String, Object> importSample(long knowledgeBaseId, Long userId, boolean force) {
        Long existing = entityMapper.selectCount(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKnowledgeBaseId, knowledgeBaseId));
        if (existing > 0) {
            // force 同样拒绝: 示例数据绝不与真实抽取数据混存, 保证实验数据可信
            throw new BusinessException(400, "该知识库图谱非空(" + existing + " 个实体)。示例数据仅在空图谱导入, "
                    + "如需重新导入请先清空图谱(force=true 覆盖同样会被拒绝以防混淆真实数据)。");
        }
        // 示例数据: 来自公开漏洞常识(Log4Shell/SQL注入等), 明确标注 sample_import,
        // 不与文档抽取数据混淆。证据字段标注"示例数据"来源, 前端明显标识。
        String sampleEvidence = "[示例数据] 来自公开漏洞知识(Log4Shell/SQL注入防御常识), 非本知识库文档抽取。";
        List<Map<String, Object>> entities = List.of(
                Map.of("name", "CVE-2021-44228", "type", "CVE",
                        "description", "Log4Shell: log4j-core JNDI 注入远程代码执行漏洞",
                        "mentionCount", 3, "confidence", 0.98),
                Map.of("name", "CWE-502", "type", "CWE",
                        "description", "不可信数据反序列化弱点类别", "mentionCount", 1, "confidence", 0.9),
                Map.of("name", "log4j", "type", "PRODUCT",
                        "description", "Apache Log4j2 日志组件", "mentionCount", 2, "confidence", 0.95),
                Map.of("name", "JNDI注入", "type", "ATTACK_TECH",
                        "description", "通过 JNDI 查找加载远程对象的攻击技术",
                        "mentionCount", 2, "confidence", 0.9),
                Map.of("name", "SQL注入", "type", "ATTACK_TECH",
                        "description", "将恶意 SQL 插入查询参数的注入攻击",
                        "mentionCount", 3, "confidence", 0.95),
                Map.of("name", "参数化查询", "type", "DEFENSE",
                        "description", "使用预编译语句与参数绑定防御注入",
                        "mentionCount", 2, "confidence", 0.95),
                Map.of("name", "最小权限原则", "type", "DEFENSE",
                        "description", "限制数据库账号权限以缩小危害范围",
                        "mentionCount", 1, "confidence", 0.9));
        List<Map<String, Object>> relations = List.of(
                Map.of("source", "CVE-2021-44228", "target", "CWE-502", "type", "BELONGS_TO_CWE",
                        "confidence", 0.95, "evidenceText", sampleEvidence + " CVE-2021-44228 归类于 CWE-502。",
                        "evidenceChunkIndex", 0, "method", "sample_import"),
                Map.of("source", "CVE-2021-44228", "target", "log4j", "type", "AFFECTS_PRODUCT",
                        "confidence", 0.98, "evidenceText", sampleEvidence + " CVE-2021-44228 影响 log4j-core。",
                        "evidenceChunkIndex", 0, "method", "sample_import"),
                Map.of("source", "CVE-2021-44228", "target", "JNDI注入", "type", "RELATED_ATTACK",
                        "confidence", 0.92, "evidenceText", sampleEvidence + " 利用方式为 JNDI 注入。",
                        "evidenceChunkIndex", 0, "method", "sample_import"),
                Map.of("source", "JNDI注入", "target", "参数化查询", "type", "MITIGATED_BY",
                        "confidence", 0.4, "evidenceText", "低置信度示例: 应被过滤不入库。",
                        "evidenceChunkIndex", 0, "method", "sample_import"),
                Map.of("source", "SQL注入", "target", "参数化查询", "type", "MITIGATED_BY",
                        "confidence", 0.95, "evidenceText", sampleEvidence + " 参数化查询是 SQL 注入的核心防御。",
                        "evidenceChunkIndex", 0, "method", "sample_import"),
                Map.of("source", "SQL注入", "target", "最小权限原则", "type", "MITIGATED_BY",
                        "confidence", 0.88, "evidenceText", sampleEvidence + " 最小权限可降低 SQL 注入危害范围。",
                        "evidenceChunkIndex", 0, "method", "sample_import"));
        // 注: 置信度过低(<0.55)的示范性条目同样入库(前端展示置信度,
        // 检索侧 graph_expand 按阈值过滤 —— 示例同时演示"低置信关系不进入证据"的行为)
        Map<String, Object> created = upsertFromCompile(knowledgeBaseId, entities, relations, 0L);
        created.put("sample", true);
        created.put("note", "示例图谱数据(公开漏洞常识, 明确标注, 可一键清空)");
        auditService.record("graph_import", "kb", String.valueOf(knowledgeBaseId),
                Map.of("entities", created.get("entitiesCreated"), "relations", created.get("relationsCreated"),
                        "sample", true));
        return created;
    }

    @Override
    @Transactional
    public int deleteByKnowledgeBase(long knowledgeBaseId) {
        int relations = relationMapper.delete(new LambdaQueryWrapper<GraphRelation>()
                .eq(GraphRelation::getKnowledgeBaseId, knowledgeBaseId));
        int entities = entityMapper.delete(new LambdaQueryWrapper<GraphEntity>()
                .eq(GraphEntity::getKnowledgeBaseId, knowledgeBaseId));
        log.info("图谱清空: kb={}, relations={}, entities={}", knowledgeBaseId, relations, entities);
        auditService.record("graph_delete", "kb", String.valueOf(knowledgeBaseId),
                Map.of("relations", relations, "entities", entities));
        return relations + entities;
    }

    // ------------------------------------------------------------------

    static String normalize(String name) {
        return name == null ? "" : name.replaceAll("\\s+", "").trim().toLowerCase();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> safeList(List<Map<String, Object>> list) {
        return list == null ? List.of() : list;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String upper(Object value) {
        return str(value).toUpperCase();
    }

    private static int intVal(Object value, int fallback) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(str(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Long longVal(Object value, Long fallback) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(str(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static BigDecimal decVal(Object value, String fallback) {
        if (value instanceof Number n) {
            return BigDecimal.valueOf(n.doubleValue()).setScale(3, RoundingMode.HALF_UP);
        }
        try {
            return new BigDecimal(str(value)).setScale(3, RoundingMode.HALF_UP);
        } catch (NumberFormatException e) {
            return new BigDecimal(fallback);
        }
    }

    private static String toJsonOrNull(Object value) {
        if (value == null) {
            return null;
        }
        String json = JsonUtil.toJson(value);
        return json.length() > 2000 ? json.substring(0, 2000) : json;
    }
}
