package com.cyberrag.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.cyberrag.dto.wiki.WikiPageUpdateRequest;
import com.cyberrag.entity.WikiCompileTask;
import com.cyberrag.entity.WikiPage;
import com.cyberrag.entity.WikiPageVersion;

import java.util.List;
import java.util.Map;

/**
 * Wiki 知识编译服务: 文档 → 抽取 → 页面生成/版本/索引 → 图谱写入。
 *
 * 编译为幂等操作: 重复编译同一文档更新既有页面而非重复创建。
 */
public interface WikiService {

    /** 触发知识编译(异步执行, 立即返回任务记录; 状态通过 tasks 接口轮询)。 */
    WikiCompileTask compileAsync(long knowledgeBaseId, long documentId, Long userId);

    /** 同步执行编译(内部: 异步任务的工作体)。 */
    WikiCompileTask compileSync(long knowledgeBaseId, long documentId, Long userId);

    /** 页面分页(支持标题/状态/类型过滤)。 */
    IPage<WikiPage> pagePages(long page, long size, long knowledgeBaseId,
                              String keyword, String status, String pageType);

    /** 页面详情(含证据引用/关联实体/双向关联页面)。 */
    Map<String, Object> detail(long pageId);

    /** 版本历史。 */
    List<WikiPageVersion> versions(long pageId);

    /** 人工编辑页面(生成新版本, 状态 PUBLISHED, 重建向量索引)。 */
    WikiPage updatePage(long pageId, WikiPageUpdateRequest request, Long userId);

    /** 人工审核(approve: PUBLISHED / reject: DRAFT)。 */
    WikiPage review(long pageId, boolean approve, Long userId);

    /** 回滚到历史版本(生成新版本号, 内容为历史快照)。 */
    WikiPage restoreVersion(long pageId, long versionId, Long userId);

    /** 删除页面(逻辑删除 + 移除向量索引)。 */
    void deletePage(long pageId);

    /** 编译任务历史。 */
    IPage<WikiCompileTask> pageTasks(long page, long size, long knowledgeBaseId);

    /** Wiki 语义检索(转发 rag-service)。 */
    List<Map<String, Object>> search(List<Long> knowledgeBaseIds, String query, int topK);

    /** Wiki 统计: {pageCount, publishedCount, needsReviewCount, conflictCount, versionCount, latestCompile}。 */
    Map<String, Object> stats(long knowledgeBaseId);

    /** 导入示例 Wiki 页面(明确标注, 仅空库可用; 附带示例图谱)。 */
    Map<String, Object> importSample(long knowledgeBaseId, Long userId);
}
