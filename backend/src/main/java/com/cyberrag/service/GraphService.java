package com.cyberrag.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.cyberrag.entity.GraphEntity;

import java.util.List;
import java.util.Map;

/**
 * 知识图谱服务: 实体/关系持久化(MySQL 关系表)与有限深度遍历。
 *
 * 遍历安全约束: 深度上限(≤2)、访问节点上限、时间预算; 超限标记 truncated 并停止。
 */
public interface GraphService {

    /** 实体/关系批量入库(知识编译产物; 去重合并, 返回 {entitiesCreated, relationsCreated})。 */
    Map<String, Object> upsertFromCompile(long knowledgeBaseId,
                                          List<Map<String, Object>> entities,
                                          List<Map<String, Object>> relations,
                                          Long sourceDocumentId);

    /**
     * 内部邻域查询(rag-service 图增强调用)。
     * 返回 {entities: [{id,name,type}], relations: [{sourceId,targetId,type,confidence,
     * evidence_text,evidence_document_id}], truncated}。
     */
    Map<String, Object> lookup(List<Long> knowledgeBaseIds, List<String> entityNames,
                               int depth, int maxNodes);

    /** 可视化子图: {nodes, edges, stats, truncated}(focus 为空时取置信度最高的核心实体)。 */
    Map<String, Object> overview(long knowledgeBaseId, String focus, int depth, int maxNodes);

    /** 图谱统计: {entityCount, relationCount, byType, avgConfidence}。 */
    Map<String, Object> stats(long knowledgeBaseId);

    /** 实体分页检索。 */
    IPage<GraphEntity> pageEntities(long page, long size, long knowledgeBaseId,
                                    String keyword, String entityType);

    /** 实体邻接关系(点击实体查看)。 */
    Map<String, Object> entityDetail(long knowledgeBaseId, long entityId);

    /**
     * 导入示例图谱数据(明确标注: 来自公开漏洞常识, 非本知识库文档抽取)。
     * 仅在图谱为空时可用; force=true 同样拒绝(示例数据绝不与真实抽取数据混存)。
     */
    Map<String, Object> importSample(long knowledgeBaseId, Long userId, boolean force);

    /** 清空知识库图谱(级联逻辑删除实体与关系)。 */
    int deleteByKnowledgeBase(long knowledgeBaseId);
}
