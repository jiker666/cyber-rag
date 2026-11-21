package com.cyberrag.service;

import com.cyberrag.BaseTest;
import com.cyberrag.common.constants.Constants;
import com.cyberrag.common.exception.BusinessException;
import com.cyberrag.dto.wiki.WikiPageUpdateRequest;
import com.cyberrag.entity.Document;
import com.cyberrag.entity.GraphRelation;
import com.cyberrag.entity.WikiCompileTask;
import com.cyberrag.entity.WikiPage;
import com.cyberrag.entity.WikiPageVersion;
import com.cyberrag.entity.WikiSourceRef;
import com.cyberrag.mapper.DocumentMapper;
import com.cyberrag.mapper.GraphRelationMapper;
import com.cyberrag.mapper.WikiPageMapper;
import com.cyberrag.mapper.WikiPageVersionMapper;
import com.cyberrag.mapper.WikiSourceRefMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Wiki 知识编译服务测试: 编排 rag-service 抽取产物 → 页面/版本/证据/图谱持久化。
 *
 * H2 为类级共享库, 每个用例使用独立知识库 ID 隔离数据。
 */
class WikiServiceTest extends BaseTest {

    @Autowired
    private WikiService wikiService;

    @Autowired
    private DocumentMapper documentMapper;
    @Autowired
    private WikiPageMapper pageMapper;
    @Autowired
    private WikiPageVersionMapper versionMapper;
    @Autowired
    private WikiSourceRefMapper sourceRefMapper;
    @Autowired
    private GraphRelationMapper relationMapper;

    /** 独立知识库 ID 序列(避开种子数据 1/2) */
    private static final AtomicLong KB_SEQ = new AtomicLong(2000);

    private long seedKbWithDocument() {
        long kb = KB_SEQ.getAndIncrement();
        Document doc = new Document();
        doc.setKnowledgeBaseId(kb);
        doc.setName("SQL注入防护指南.md");
        doc.setFileType("md");
        doc.setStatus(Constants.DOC_COMPLETED);
        doc.setChunkCount(3);
        documentMapper.insert(doc);
        CURRENT_DOC.set(doc.getId());
        return kb;
    }

    private final ThreadLocal<Long> CURRENT_DOC = new ThreadLocal<>();

    private long docId() {
        return CURRENT_DOC.get();
    }

    private Map<String, Object> compilePayload() {
        return Map.of(
                "chunkCount", 3,
                "llmUsed", true,
                "llmFailures", 0,
                "durationMs", 120,
                "pages", List.of(
                        Map.of("op", "create", "title", "SQL注入", "pageType", "technique",
                                "summary", "将恶意 SQL 插入查询参数的注入攻击",
                                "contentMd", "# SQL注入\n正文",
                                "tags", List.of("注入"),
                                "entityRefs", List.of("SQL注入", "参数化查询"),
                                "sourceRefs", List.of(Map.of(
                                        "documentId", 1, "chunkIndex", 2,
                                        "evidenceText", "SQL 注入通过拼接查询参数实现")),
                                "changeSummary", "初次编译", "generatedBy", "llm"),
                        Map.of("op", "create", "title", "参数化查询", "pageType", "mitigation",
                                "summary", "预编译语句防御注入",
                                "contentMd", "# 参数化查询\n正文",
                                "tags", List.of("防御"),
                                "entityRefs", List.of("参数化查询", "SQL注入"),
                                "sourceRefs", List.of(Map.of(
                                        "documentId", 1, "chunkIndex", 1,
                                        "evidenceText", "参数化查询将参数与 SQL 结构分离")),
                                "changeSummary", "初次编译", "generatedBy", "llm")),
                "entities", List.of(
                        Map.of("name", "SQL注入", "type", "ATTACK_TECH",
                                "description", "注入攻击", "mentionCount", 3, "confidence", 0.95),
                        Map.of("name", "参数化查询", "type", "DEFENSE",
                                "description", "防御措施", "mentionCount", 2, "confidence", 0.9)),
                "relations", List.of(Map.of(
                        "source", "SQL注入", "target", "参数化查询", "type", "MITIGATED_BY",
                        "evidenceText", "文档指出参数化查询可防御 SQL 注入",
                        "evidenceDocumentId", 1, "confidence", 0.9)));
    }

    @Test
    void compileSync_persists_pages_versions_refs_graph_and_links() {
        long kb = seedKbWithDocument();
        when(ragServiceClient.wikiCompile(anyLong(), anyLong(), anyString(), any(), anyBoolean()))
                .thenReturn(compilePayload());

        WikiCompileTask task = wikiService.compileSync(kb, docId(), 1L);

        assertEquals("COMPLETED", task.getStatus());
        assertEquals(2, task.getPagesCreated());
        assertEquals(0, task.getPagesUpdated());
        assertEquals(2, task.getEntitiesCreated());
        assertEquals(1, task.getRelationsCreated());
        assertNotNull(task.getStartedAt());
        assertNotNull(task.getFinishedAt());

        // 页面 + 版本 + 证据
        List<WikiPage> pages = pageMapper.selectList(new LambdaQueryWrapper<WikiPage>()
                .eq(WikiPage::getKnowledgeBaseId, kb));
        assertEquals(2, pages.size());
        for (WikiPage page : pages) {
            assertEquals(1, page.getVersion());
            assertEquals(1, page.getSourceCount());
            assertEquals("NEEDS_REVIEW", page.getStatus());
        }
        assertEquals(2, versionMapper.selectCount(new LambdaQueryWrapper<WikiPageVersion>()
                .in(WikiPageVersion::getPageId, pages.stream().map(WikiPage::getId).toList())));
        assertEquals(2, sourceRefMapper.selectCount(new LambdaQueryWrapper<WikiSourceRef>()
                .in(WikiSourceRef::getPageId, pages.stream().map(WikiPage::getId).toList())));

        // 图谱关系带证据入库
        List<GraphRelation> relations = relationMapper.selectList(
                new LambdaQueryWrapper<GraphRelation>().eq(GraphRelation::getKnowledgeBaseId, kb));
        assertEquals(1, relations.size());
        assertTrue(relations.get(0).getEvidenceText().contains("参数化查询"));

        // 共享实体引用 → 页面互链(两页互为唯一关联)
        WikiPage pageA = pages.stream().filter(p -> "SQL注入".equals(p.getTitle())).findFirst().orElseThrow();
        WikiPage pageB = pages.stream().filter(p -> "参数化查询".equals(p.getTitle())).findFirst().orElseThrow();
        assertNotNull(pageA.getLinkedPageIds());
        assertTrue(pageA.getLinkedPageIds().contains(String.valueOf(pageB.getId())));
        assertNotNull(pageB.getLinkedPageIds());
        assertTrue(pageB.getLinkedPageIds().contains(String.valueOf(pageA.getId())));
    }

    @Test
    void compileSync_is_idempotent_update_op_increments_version() {
        long kb = seedKbWithDocument();
        when(ragServiceClient.wikiCompile(anyLong(), anyLong(), anyString(), any(), anyBoolean()))
                .thenReturn(compilePayload());
        wikiService.compileSync(kb, docId(), 1L);
        WikiPage created = pageMapper.selectList(new LambdaQueryWrapper<WikiPage>()
                .eq(WikiPage::getKnowledgeBaseId, kb)
                .eq(WikiPage::getTitle, "SQL注入")).get(0);

        // 二次编译: 同标题页面 op=update
        Map<String, Object> second = Map.of(
                "pages", List.of(Map.of(
                        "op", "update", "pageId", created.getId(),
                        "title", "SQL注入", "pageType", "technique",
                        "summary", "更新后的摘要", "contentMd", "# SQL注入\n新正文",
                        "entityRefs", List.of("SQL注入"),
                        "sourceRefs", List.of(Map.of(
                                "documentId", 1, "chunkIndex", 0,
                                "evidenceText", "新的证据片段")),
                        "changeSummary", "文档更新触发重编译", "generatedBy", "llm")),
                "entities", List.of(), "relations", List.of());
        when(ragServiceClient.wikiCompile(anyLong(), anyLong(), anyString(), any(), anyBoolean()))
                .thenReturn(second);
        WikiCompileTask task2 = wikiService.compileSync(kb, docId(), 1L);

        assertEquals("COMPLETED", task2.getStatus());
        assertEquals(1, task2.getPagesUpdated());
        WikiPage updated = pageMapper.selectById(created.getId());
        assertEquals(2, updated.getVersion());
        assertEquals("更新后的摘要", updated.getSummary());
        // 版本历史累积且证据引用全量替换
        assertEquals(2, versionMapper.selectCount(new LambdaQueryWrapper<WikiPageVersion>()
                .eq(WikiPageVersion::getPageId, created.getId())));
        List<WikiSourceRef> refs = sourceRefMapper.selectList(new LambdaQueryWrapper<WikiSourceRef>()
                .eq(WikiSourceRef::getPageId, created.getId()));
        assertEquals(1, refs.size());
        assertEquals("新的证据片段", refs.get(0).getEvidenceText());
    }

    @Test
    void compileSync_failure_marks_task_failed() {
        long kb = seedKbWithDocument();
        when(ragServiceClient.wikiCompile(anyLong(), anyLong(), anyString(), any(), anyBoolean()))
                .thenThrow(new BusinessException(502, "AI 服务错误: 抽取超时"));
        assertThrows(BusinessException.class, () -> wikiService.compileSync(kb, docId(), 1L));
        WikiCompileTask task = wikiService.pageTasks(1, 10, 0).getRecords().get(0);
        assertEquals("FAILED", task.getStatus());
        assertTrue(task.getErrorMsg().contains("抽取超时"));
    }

    @Test
    void review_transitions_status() {
        long kb = seedKbWithDocument();
        when(ragServiceClient.wikiCompile(anyLong(), anyLong(), anyString(), any(), anyBoolean()))
                .thenReturn(compilePayload());
        wikiService.compileSync(kb, docId(), 1L);
        WikiPage page = pageMapper.selectList(new LambdaQueryWrapper<WikiPage>()
                .eq(WikiPage::getKnowledgeBaseId, kb)
                .eq(WikiPage::getTitle, "SQL注入")).get(0);

        WikiPage approved = wikiService.review(page.getId(), true, 1L);
        assertEquals(Constants.WIKI_PUBLISHED, approved.getStatus());
        assertNotNull(approved.getReviewedAt());

        WikiPage rejected = wikiService.review(page.getId(), false, 1L);
        assertEquals(Constants.WIKI_DRAFT, rejected.getStatus());
    }

    @Test
    void update_and_restore_version_roundtrip() {
        long kb = seedKbWithDocument();
        when(ragServiceClient.wikiCompile(anyLong(), anyLong(), anyString(), any(), anyBoolean()))
                .thenReturn(compilePayload());
        wikiService.compileSync(kb, docId(), 1L);
        WikiPage page = pageMapper.selectList(new LambdaQueryWrapper<WikiPage>()
                .eq(WikiPage::getKnowledgeBaseId, kb)
                .eq(WikiPage::getTitle, "SQL注入")).get(0);
        Long v1Id = versionMapper.selectList(new LambdaQueryWrapper<WikiPageVersion>()
                        .eq(WikiPageVersion::getPageId, page.getId()))
                .get(0).getId();

        WikiPageUpdateRequest request = new WikiPageUpdateRequest();
        request.setSummary("人工修订摘要");
        request.setContentMd("# SQL注入\n人工修订后的正文");
        request.setChangeSummary("补充防御章节");
        WikiPage edited = wikiService.updatePage(page.getId(), request, 1L);
        assertEquals(2, edited.getVersion());
        assertEquals("human", edited.getGeneratedBy());
        assertEquals(Constants.WIKI_PUBLISHED, edited.getStatus());

        WikiPage restored = wikiService.restoreVersion(page.getId(), v1Id, 1L);
        assertEquals(3, restored.getVersion());
        assertEquals("# SQL注入\n正文", pageMapper.selectById(page.getId()).getContentMd());
    }

    @Test
    void restore_rejects_version_of_other_page() {
        long kb = seedKbWithDocument();
        when(ragServiceClient.wikiCompile(anyLong(), anyLong(), anyString(), any(), anyBoolean()))
                .thenReturn(compilePayload());
        wikiService.compileSync(kb, docId(), 1L);
        List<WikiPage> pages = pageMapper.selectList(new LambdaQueryWrapper<WikiPage>()
                .eq(WikiPage::getKnowledgeBaseId, kb));
        Long otherVersionId = versionMapper.selectList(new LambdaQueryWrapper<WikiPageVersion>()
                        .eq(WikiPageVersion::getPageId, pages.get(1).getId()))
                .get(0).getId();
        assertThrows(BusinessException.class,
                () -> wikiService.restoreVersion(pages.get(0).getId(), otherVersionId, 1L));
    }

    @Test
    void importSample_rejects_non_empty_kb() {
        long kb = seedKbWithDocument();
        when(ragServiceClient.wikiCompile(anyLong(), anyLong(), anyString(), any(), anyBoolean()))
                .thenReturn(compilePayload());
        wikiService.compileSync(kb, docId(), 1L);
        BusinessException e = assertThrows(BusinessException.class,
                () -> wikiService.importSample(kb, 1L));
        assertTrue(e.getMessage().contains("示例数据仅在空库导入"));
    }

    @Test
    void importSample_creates_marked_pages_in_empty_kb() {
        long kb = KB_SEQ.getAndIncrement();
        Map<String, Object> result = wikiService.importSample(kb, 1L);
        assertEquals(2, ((Number) result.get("pagesCreated")).intValue());
        List<WikiPage> pages = pageMapper.selectList(new LambdaQueryWrapper<WikiPage>()
                .eq(WikiPage::getKnowledgeBaseId, kb));
        assertEquals(2, pages.size());
        assertTrue(pages.stream().allMatch(p -> "sample_import".equals(p.getGeneratedBy())));
        assertTrue(pages.stream().allMatch(p -> p.getContentMd().contains("[示例数据]")));
    }

    @Test
    void stats_reports_counts() {
        long kb = seedKbWithDocument();
        when(ragServiceClient.wikiCompile(anyLong(), anyLong(), anyString(), any(), anyBoolean()))
                .thenReturn(compilePayload());
        wikiService.compileSync(kb, docId(), 1L);
        Map<String, Object> stats = wikiService.stats(kb);
        assertEquals(2L, stats.get("pageCount"));
        assertEquals(2L, stats.get("needsReviewCount"));
        assertNotNull(stats.get("latestCompile"));
    }
}
