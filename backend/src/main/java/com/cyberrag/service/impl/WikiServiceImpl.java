package com.cyberrag.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cyberrag.common.constants.Constants;
import com.cyberrag.common.exception.BusinessException;
import com.cyberrag.dto.wiki.WikiPageUpdateRequest;
import com.cyberrag.entity.Document;
import com.cyberrag.entity.WikiCompileTask;
import com.cyberrag.entity.WikiPage;
import com.cyberrag.entity.WikiPageVersion;
import com.cyberrag.entity.WikiSourceRef;
import com.cyberrag.integration.RagServiceClient;
import com.cyberrag.mapper.DocumentMapper;
import com.cyberrag.mapper.WikiCompileTaskMapper;
import com.cyberrag.mapper.WikiPageMapper;
import com.cyberrag.mapper.WikiPageVersionMapper;
import com.cyberrag.mapper.WikiSourceRefMapper;
import com.cyberrag.service.AuditService;
import com.cyberrag.service.GraphService;
import com.cyberrag.service.WikiService;
import com.cyberrag.util.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Wiki 知识编译实现: 编排 rag-service 抽取与 MySQL 持久化。
 *
 * 事务边界: 编译为长任务(LLM 逐块抽取), 不持数据库事务;
 * 页面级写入(页面/版本/证据)在独立小事务中逐页提交, 失败跳过并计数。
 */
@Slf4j
@Service
public class WikiServiceImpl implements WikiService {

    private final WikiPageMapper pageMapper;
    private final WikiPageVersionMapper versionMapper;
    private final WikiSourceRefMapper sourceRefMapper;
    private final WikiCompileTaskMapper taskMapper;
    private final DocumentMapper documentMapper;
    private final RagServiceClient ragClient;
    private final GraphService graphService;
    private final AuditService auditService;
    private final boolean compileUseLlm;

    /** 编译工作线程(与请求线程解耦, 前端轮询任务状态) */
    private final ExecutorService COMPILE_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "wiki-compile");
        t.setDaemon(true);
        return t;
    });

    public WikiServiceImpl(WikiPageMapper pageMapper,
                           WikiPageVersionMapper versionMapper,
                           WikiSourceRefMapper sourceRefMapper,
                           WikiCompileTaskMapper taskMapper,
                           DocumentMapper documentMapper,
                           RagServiceClient ragClient,
                           GraphService graphService,
                           AuditService auditService,
                           @Value("${app.wiki.compile-use-llm:true}") boolean compileUseLlm) {
        this.pageMapper = pageMapper;
        this.versionMapper = versionMapper;
        this.sourceRefMapper = sourceRefMapper;
        this.taskMapper = taskMapper;
        this.documentMapper = documentMapper;
        this.ragClient = ragClient;
        this.graphService = graphService;
        this.auditService = auditService;
        this.compileUseLlm = compileUseLlm;
    }

    // ------------------------------------------------------------------
    // 编译流水线
    // ------------------------------------------------------------------

    @Override
    public WikiCompileTask compileAsync(long knowledgeBaseId, long documentId, Long userId) {
        Document doc = requireDocument(documentId, knowledgeBaseId);
        // 同一文档不可并发编译(幂等保护: 存在 RUNNING 任务时拒绝)
        Long running = taskMapper.selectCount(new LambdaQueryWrapper<WikiCompileTask>()
                .eq(WikiCompileTask::getDocumentId, documentId)
                .eq(WikiCompileTask::getStatus, "RUNNING"));
        if (running > 0) {
            throw new BusinessException(409, "该文档正在编译中, 请稍后刷新任务状态");
        }
        WikiCompileTask task = new WikiCompileTask();
        task.setKnowledgeBaseId(knowledgeBaseId);
        task.setDocumentId(documentId);
        task.setStatus("PENDING");
        task.setPagesCreated(0);
        task.setPagesUpdated(0);
        task.setEntitiesCreated(0);
        task.setRelationsCreated(0);
        task.setCreatedBy(userId);
        taskMapper.insert(task);
        long taskId = task.getId();
        COMPILE_EXECUTOR.execute(() -> {
            try {
                compileSync(knowledgeBaseId, documentId, userId);
            } catch (Exception e) {
                log.error("异步编译失败: doc={}", documentId, e);
            }
        });
        log.info("知识编译已排队: task={}, doc={}, kb={}", taskId, documentId, knowledgeBaseId);
        return taskMapper.selectById(taskId);
    }

    @Override
    public WikiCompileTask compileSync(long knowledgeBaseId, long documentId, Long userId) {
        Document doc = requireDocument(documentId, knowledgeBaseId);
        WikiCompileTask task = taskMapper.selectList(new LambdaQueryWrapper<WikiCompileTask>()
                        .eq(WikiCompileTask::getDocumentId, documentId)
                        .eq(WikiCompileTask::getStatus, "PENDING")
                        .orderByDesc(WikiCompileTask::getId)
                        .last("LIMIT 1"))
                .stream().findFirst().orElseGet(() -> {
                    WikiCompileTask created = new WikiCompileTask();
                    created.setKnowledgeBaseId(knowledgeBaseId);
                    created.setDocumentId(documentId);
                    created.setStatus("PENDING");
                    created.setPagesCreated(0);
                    created.setPagesUpdated(0);
                    created.setEntitiesCreated(0);
                    created.setRelationsCreated(0);
                    created.setCreatedBy(userId);
                    taskMapper.insert(created);
                    return created;
                });
        task.setStatus("RUNNING");
        task.setStartedAt(LocalDateTime.now());
        taskMapper.updateById(task);

        try {
            // 1. 既有页面简报(幂等: 匹配命中则更新而非重建)
            List<Map<String, Object>> existingPages = new ArrayList<>();
            pageMapper.selectList(new LambdaQueryWrapper<WikiPage>()
                            .eq(WikiPage::getKnowledgeBaseId, knowledgeBaseId))
                    .forEach(p -> {
                        Map<String, Object> brief = new HashMap<>();
                        brief.put("pageId", p.getId());
                        brief.put("title", p.getTitle());
                        brief.put("pageType", p.getPageType());
                        brief.put("summary", p.getSummary());
                        brief.put("contentMd", p.getContentMd());
                        brief.put("version", p.getVersion());
                        brief.put("entityRefs", parseStringList(p.getEntityRefs()));
                        existingPages.add(brief);
                    });

            // 2. 调用 rag-service 编译(阻塞)
            Map<String, Object> data = ragClient.wikiCompile(knowledgeBaseId, documentId,
                    doc.getName(), existingPages, compileUseLlm);

            // 3. 页面持久化(逐页独立提交, 单页失败不回滚整体)
            int created = 0;
            int updated = 0;
            List<Map<String, Object>> pages = listVal(data.get("pages"));
            List<String> allConflicts = new ArrayList<>();
            for (Map<String, Object> pageData : pages) {
                try {
                    boolean isCreate = "create".equals(str(pageData.get("op")));
                    if (isCreate) {
                        persistNewPage(pageData, knowledgeBaseId, documentId, task.getId());
                        created++;
                    } else {
                        persistPageUpdate(pageData, documentId, task.getId());
                        updated++;
                    }
                    Object conflicts = pageData.get("conflicts");
                    if (conflicts instanceof List<?> list && !list.isEmpty()) {
                        allConflicts.add(str(pageData.get("title")) + ": " + JsonUtil.toJson(conflicts));
                    }
                } catch (Exception e) {
                    log.warn("页面持久化失败(跳过): title={}, error={}",
                            pageData.get("title"), e.getMessage());
                }
            }

            // 4. 图谱写入(实体/关系, 带证据)
            Map<String, Object> graphCreated = graphService.upsertFromCompile(
                    knowledgeBaseId, listVal(data.get("entities")), listVal(data.get("relations")), documentId);

            // 5. 页面互链解析(共享实体引用 → linkedPageIds)
            relinkPages(knowledgeBaseId);

            // 6. 任务收尾
            task.setStatus("COMPLETED");
            task.setPagesCreated(created);
            task.setPagesUpdated(updated);
            task.setEntitiesCreated(intVal(graphCreated.get("entitiesCreated")));
            task.setRelationsCreated(intVal(graphCreated.get("relationsCreated")));
            if (!allConflicts.isEmpty()) {
                String conflictsJson = JsonUtil.toJson(allConflicts);
                task.setConflicts(conflictsJson.length() > 8000 ? conflictsJson.substring(0, 8000) : conflictsJson);
            }
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("chunkCount", intVal(data.get("chunkCount")));
            summary.put("llmUsed", Boolean.TRUE.equals(data.get("llmUsed")));
            summary.put("llmFailures", intVal(data.get("llmFailures")));
            summary.put("durationMs", intVal(data.get("durationMs")));
            task.setResult(JsonUtil.toJson(summary));
            task.setFinishedAt(LocalDateTime.now());
            taskMapper.updateById(task);

            auditService.record("wiki_compile", "document", String.valueOf(documentId),
                    Map.of("kb", knowledgeBaseId, "pagesCreated", created, "pagesUpdated", updated,
                            "entitiesCreated", task.getEntitiesCreated(),
                            "relationsCreated", task.getRelationsCreated(),
                            "conflicts", allConflicts.size()),
                    String.valueOf(task.getId()));
            log.info("知识编译完成: task={}, doc={}, created={}, updated={}, conflicts={}",
                    task.getId(), documentId, created, updated, allConflicts.size());
            return task;
        } catch (Exception e) {
            task.setStatus("FAILED");
            task.setErrorMsg(abbreviate(e.getMessage(), 1000));
            task.setFinishedAt(LocalDateTime.now());
            taskMapper.updateById(task);
            log.error("知识编译失败: task={}, doc={}", task.getId(), documentId, e);
            auditService.record("wiki_compile", "document", String.valueOf(documentId),
                    Map.of("kb", knowledgeBaseId, "error", abbreviate(e.getMessage(), 200)),
                    String.valueOf(task.getId()));
            throw e instanceof BusinessException be ? be : new BusinessException(500, "知识编译失败: " + abbreviate(e.getMessage(), 200));
        }
    }

    private void persistNewPage(Map<String, Object> data, long kbId, long documentId, long taskId) {
        WikiPage page = new WikiPage();
        page.setKnowledgeBaseId(kbId);
        page.setTitle(str(data.get("title")));
        page.setPageType(defaultStr(data.get("pageType"), "concept"));
        page.setSummary(str(data.get("summary")));
        page.setContentMd(str(data.get("contentMd")));
        page.setStatus(pageStatus(data));
        page.setTags(JsonUtil.toJson(listVal(data.get("tags"))));
        page.setEntityRefs(JsonUtil.toJson(listVal(data.get("entityRefs"))));
        page.setVersion(1);
        page.setCompileTaskId(taskId);
        page.setGeneratedBy(defaultStr(data.get("generatedBy"), "llm"));
        page.setSourceCount(0);
        pageMapper.insert(page);

        List<Map<String, Object>> refs = listVal(data.get("sourceRefs"));
        saveVersionAndRefs(page, refs, str(data.get("changeSummary")), null);
        // 向量索引(失败仅告警: 页面已落库, 可重建索引)
        indexQuietly(page);
    }

    private void persistPageUpdate(Map<String, Object> data, long documentId, long taskId) {
        Long pageId = longVal(data.get("pageId"));
        WikiPage page = pageId == null ? null : pageMapper.selectById(pageId);
        if (page == null) {
            // 更新目标不存在(如页面已被删除): 降级为新建, 保证编译产物不丢失
            log.warn("更新目标页面不存在(改为新建): pageId={}", pageId);
            persistNewPage(data, documentId2Kb(documentId), documentId, taskId);
            return;
        }
        page.setSummary(StringUtils.hasText(str(data.get("summary"))) ? str(data.get("summary")) : page.getSummary());
        page.setContentMd(str(data.get("contentMd")));
        page.setPageType(StringUtils.hasText(str(data.get("pageType"))) ? str(data.get("pageType")) : page.getPageType());
        page.setEntityRefs(JsonUtil.toJson(mergeRefs(page.getEntityRefs(), listVal(data.get("entityRefs")))));
        page.setStatus(pageStatus(data));
        page.setGeneratedBy(defaultStr(data.get("generatedBy"), page.getGeneratedBy()));
        page.setCompileTaskId(taskId);
        page.setVersion(page.getVersion() + 1);
        pageMapper.updateById(page);

        List<Map<String, Object>> refs = listVal(data.get("sourceRefs"));
        saveVersionAndRefs(page, refs, str(data.get("changeSummary")), null);
        indexQuietly(page);
    }

    /** 落当前版本快照 + 替换页面证据引用。 */
    private void saveVersionAndRefs(WikiPage page, List<Map<String, Object>> refs,
                                    String changeSummary, Long userId) {
        WikiPageVersion version = new WikiPageVersion();
        version.setPageId(page.getId());
        version.setVersion(page.getVersion());
        version.setTitle(page.getTitle());
        version.setSummary(page.getSummary());
        version.setContentMd(page.getContentMd());
        version.setChangeSummary(StringUtils.hasText(changeSummary) ? abbreviate(changeSummary, 600) : "自动编译");
        version.setSourcesSnapshot(JsonUtil.toJson(refs));
        version.setCreatedBy(userId);
        versionMapper.insert(version);

        // 证据引用: 当前版本引用全量替换(page_id 维度)
        sourceRefMapper.delete(new LambdaQueryWrapper<WikiSourceRef>()
                .eq(WikiSourceRef::getPageId, page.getId()));
        int count = 0;
        for (Map<String, Object> ref : refs) {
            WikiSourceRef sourceRef = new WikiSourceRef();
            sourceRef.setPageId(page.getId());
            sourceRef.setVersionId(version.getId());
            sourceRef.setDocumentId(longVal(ref.get("documentId")));
            sourceRef.setChunkIndex(intVal(ref.get("chunkIndex")));
            sourceRef.setPageNo(ref.get("pageNo") == null ? null : intVal(ref.get("pageNo")));
            String evidence = str(ref.get("evidenceText"));
            sourceRef.setEvidenceText(evidence.length() > 2000 ? evidence.substring(0, 2000) : evidence);
            sourceRefMapper.insert(sourceRef);
            count++;
        }
        page.setSourceCount(count);
        pageMapper.updateById(page);
    }

    private void indexQuietly(WikiPage page) {
        try {
            ragClient.wikiIndex(page.getKnowledgeBaseId(), page.getId(),
                    page.getTitle(), page.getSummary(), page.getContentMd());
        } catch (Exception e) {
            log.warn("Wiki 向量索引失败(页面已落库): pageId={}, error={}", page.getId(), e.getMessage());
        }
    }

    /** 共享实体引用的页面互链(编译后全库重算, 上限 500 页防大库慢查询)。 */
    private void relinkPages(long kbId) {
        List<WikiPage> pages = pageMapper.selectList(new LambdaQueryWrapper<WikiPage>()
                .eq(WikiPage::getKnowledgeBaseId, kbId)
                .last("LIMIT 500"));
        Map<String, List<Long>> pagesByRef = new HashMap<>();
        for (WikiPage page : pages) {
            for (String ref : parseStringList(page.getEntityRefs())) {
                String key = GraphServiceImpl.normalize(ref);
                if (!key.isBlank()) {
                    pagesByRef.computeIfAbsent(key, k -> new ArrayList<>()).add(page.getId());
                }
            }
        }
        Map<Long, Set<Long>> linked = new HashMap<>();
        for (List<Long> group : pagesByRef.values()) {
            if (group.size() < 2) {
                continue;
            }
            Set<Long> distinct = new HashSet<>(group);
            for (Long id : distinct) {
                linked.computeIfAbsent(id, k -> new HashSet<>()).addAll(distinct);
            }
        }
        for (WikiPage page : pages) {
            Set<Long> targets = new HashSet<>(linked.getOrDefault(page.getId(), Set.of()));
            targets.remove(page.getId());
            String json = targets.isEmpty() ? null : JsonUtil.toJson(targets.stream().sorted().toList());
            if (!java.util.Objects.equals(json, page.getLinkedPageIds())) {
                page.setLinkedPageIds(json);
                pageMapper.updateById(page);
            }
        }
    }

    // ------------------------------------------------------------------
    // 页面查询/编辑/审核/回滚
    // ------------------------------------------------------------------

    @Override
    public IPage<WikiPage> pagePages(long page, long size, long knowledgeBaseId,
                                     String keyword, String status, String pageType) {
        LambdaQueryWrapper<WikiPage> wrapper = new LambdaQueryWrapper<>();
        if (knowledgeBaseId > 0) {
            wrapper.eq(WikiPage::getKnowledgeBaseId, knowledgeBaseId);
        }
        if (StringUtils.hasText(keyword)) {
            wrapper.like(WikiPage::getTitle, keyword);
        }
        if (StringUtils.hasText(status)) {
            wrapper.eq(WikiPage::getStatus, status.toUpperCase());
        }
        if (StringUtils.hasText(pageType)) {
            wrapper.eq(WikiPage::getPageType, pageType);
        }
        wrapper.orderByDesc(WikiPage::getUpdatedAt);
        return pageMapper.selectPage(new Page<>(page, size), wrapper);
    }

    @Override
    public Map<String, Object> detail(long pageId) {
        WikiPage page = requirePage(pageId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("page", page);
        result.put("sources", sourceRefMapper.selectList(new LambdaQueryWrapper<WikiSourceRef>()
                .eq(WikiSourceRef::getPageId, pageId)
                .orderByAsc(WikiSourceRef::getId)));
        result.put("entityRefs", parseStringList(page.getEntityRefs()));
        List<Long> linkedIds = parseLongList(page.getLinkedPageIds());
        if (!linkedIds.isEmpty()) {
            result.put("linkedPages", pageMapper.selectBatchIds(linkedIds));
        } else {
            result.put("linkedPages", List.of());
        }
        return result;
    }

    @Override
    public List<WikiPageVersion> versions(long pageId) {
        requirePage(pageId);
        return versionMapper.selectList(new LambdaQueryWrapper<WikiPageVersion>()
                .eq(WikiPageVersion::getPageId, pageId)
                .orderByDesc(WikiPageVersion::getVersion));
    }

    @Override
    @Transactional
    public WikiPage updatePage(long pageId, WikiPageUpdateRequest request, Long userId) {
        WikiPage page = requirePage(pageId);
        if (request.getTitle() != null && !request.getTitle().isBlank()) {
            page.setTitle(request.getTitle().trim());
        }
        if (request.getSummary() != null) {
            page.setSummary(request.getSummary());
        }
        if (request.getContentMd() != null && !request.getContentMd().isBlank()) {
            page.setContentMd(request.getContentMd());
        }
        page.setVersion(page.getVersion() + 1);
        page.setGeneratedBy("human");
        page.setStatus(Constants.WIKI_PUBLISHED);
        page.setReviewedBy(userId);
        page.setReviewedAt(LocalDateTime.now());
        pageMapper.updateById(page);

        // 人工编辑: 保留既有证据引用(人工内容以原证据为依据)
        List<Map<String, Object>> refs = new ArrayList<>();
        sourceRefMapper.selectList(new LambdaQueryWrapper<WikiSourceRef>()
                        .eq(WikiSourceRef::getPageId, pageId))
                .forEach(r -> {
                    Map<String, Object> ref = new HashMap<>();
                    ref.put("documentId", r.getDocumentId());
                    ref.put("chunkIndex", r.getChunkIndex());
                    ref.put("pageNo", r.getPageNo());
                    ref.put("evidenceText", r.getEvidenceText());
                    refs.add(ref);
                });
        saveVersionAndRefs(page, refs,
                StringUtils.hasText(request.getChangeSummary()) ? request.getChangeSummary() : "人工编辑",
                userId);
        indexQuietly(page);
        auditService.record("wiki_update", "wiki_page", String.valueOf(pageId),
                Map.of("version", page.getVersion(), "by", String.valueOf(userId)));
        return page;
    }

    @Override
    @Transactional
    public WikiPage review(long pageId, boolean approve, Long userId) {
        WikiPage page = requirePage(pageId);
        page.setStatus(approve ? Constants.WIKI_PUBLISHED : Constants.WIKI_DRAFT);
        page.setReviewedBy(userId);
        page.setReviewedAt(LocalDateTime.now());
        pageMapper.updateById(page);
        auditService.record("wiki_review", "wiki_page", String.valueOf(pageId),
                Map.of("approve", approve, "by", String.valueOf(userId)));
        return page;
    }

    @Override
    @Transactional
    public WikiPage restoreVersion(long pageId, long versionId, Long userId) {
        WikiPage page = requirePage(pageId);
        WikiPageVersion snapshot = versionMapper.selectById(versionId);
        if (snapshot == null || !snapshot.getPageId().equals(pageId)) {
            throw new BusinessException(404, "版本不存在");
        }
        page.setTitle(snapshot.getTitle());
        page.setSummary(snapshot.getSummary());
        page.setContentMd(snapshot.getContentMd());
        page.setVersion(page.getVersion() + 1);
        page.setGeneratedBy("human");
        page.setStatus(Constants.WIKI_PUBLISHED);
        page.setReviewedBy(userId);
        page.setReviewedAt(LocalDateTime.now());
        pageMapper.updateById(page);
        // 回滚也生成新版本快照(历史不可变)
        List<Map<String, Object>> refs = JsonUtil.fromJson(
                StringUtils.hasText(snapshot.getSourcesSnapshot()) ? snapshot.getSourcesSnapshot() : "[]",
                new com.fasterxml.jackson.core.type.TypeReference<List<Map<String, Object>>>() {
                });
        saveVersionAndRefs(page, refs, "回滚到 v" + snapshot.getVersion(), userId);
        indexQuietly(page);
        auditService.record("wiki_update", "wiki_page", String.valueOf(pageId),
                Map.of("action", "restore", "fromVersion", snapshot.getVersion()));
        return page;
    }

    @Override
    @Transactional
    public void deletePage(long pageId) {
        WikiPage page = requirePage(pageId);
        try {
            ragClient.wikiRemove(page.getKnowledgeBaseId(), pageId);
        } catch (Exception e) {
            log.warn("Wiki 向量索引删除失败(继续删除记录): pageId={}, error={}", pageId, e.getMessage());
        }
        pageMapper.deleteById(pageId);
        auditService.record("wiki_delete", "wiki_page", String.valueOf(pageId),
                Map.of("title", page.getTitle()));
    }

    // ------------------------------------------------------------------
    // 任务/检索/统计/示例
    // ------------------------------------------------------------------

    @Override
    public IPage<WikiCompileTask> pageTasks(long page, long size, long knowledgeBaseId) {
        LambdaQueryWrapper<WikiCompileTask> wrapper = new LambdaQueryWrapper<>();
        if (knowledgeBaseId > 0) {
            wrapper.eq(WikiCompileTask::getKnowledgeBaseId, knowledgeBaseId);
        }
        wrapper.orderByDesc(WikiCompileTask::getId);
        return taskMapper.selectPage(new Page<>(page, size), wrapper);
    }

    @Override
    public List<Map<String, Object>> search(List<Long> knowledgeBaseIds, String query, int topK) {
        return ragClient.wikiSearch(knowledgeBaseIds, query, topK);
    }

    @Override
    public Map<String, Object> stats(long knowledgeBaseId) {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("pageCount", pageMapper.selectCount(pagesOf(knowledgeBaseId)));
        stats.put("publishedCount", pageMapper.selectCount(
                pagesOf(knowledgeBaseId).eq(WikiPage::getStatus, Constants.WIKI_PUBLISHED)));
        stats.put("needsReviewCount", pageMapper.selectCount(
                pagesOf(knowledgeBaseId).eq(WikiPage::getStatus, Constants.WIKI_NEEDS_REVIEW)));
        stats.put("conflictCount", pageMapper.selectCount(
                pagesOf(knowledgeBaseId).eq(WikiPage::getStatus, Constants.WIKI_CONFLICT)));
        WikiCompileTask latest = taskMapper.selectList(new LambdaQueryWrapper<WikiCompileTask>()
                        .eq(knowledgeBaseId > 0, WikiCompileTask::getKnowledgeBaseId, knowledgeBaseId)
                        .orderByDesc(WikiCompileTask::getId).last("LIMIT 1"))
                .stream().findFirst().orElse(null);
        stats.put("latestCompile", latest);
        return stats;
    }

    @Override
    @Transactional
    public Map<String, Object> importSample(long knowledgeBaseId, Long userId) {
        Long existing = pageMapper.selectCount(new LambdaQueryWrapper<WikiPage>()
                .eq(WikiPage::getKnowledgeBaseId, knowledgeBaseId));
        if (existing > 0) {
            throw new BusinessException(400, "该知识库已有 " + existing
                    + " 个 Wiki 页面。示例数据仅在空库导入, 避免与真实编译数据混淆。");
        }
        // 示例页面: 结构与编译产物一致, 证据标注"示例数据"
        String evidence = "[示例数据] 来自公开安全知识(SQL注入/Log4Shell 常识), 非本知识库文档抽取。";
        List<Map<String, Object>> pages = List.of(
                Map.of("title", "SQL注入", "pageType", "technique",
                        "summary", "将恶意 SQL 插入查询参数的注入攻击(示例条目)",
                        "contentMd", "# SQL注入\n\n**类型**: 攻击技术(示例)\n\n## 文档陈述\n\n"
                                + "- 将恶意 SQL 语句插入查询参数可读取或篡改数据。\n  > " + evidence + "\n"
                                + "- 参数化查询与预编译语句是核心防御。\n  > " + evidence + "\n\n## 关联知识\n\n参数化查询、最小权限原则",
                        "entityRefs", List.of("SQL注入", "参数化查询", "最小权限原则")),
                Map.of("title", "参数化查询", "pageType", "mitigation",
                        "summary", "使用预编译语句与参数绑定防御注入(示例条目)",
                        "contentMd", "# 参数化查询\n\n**类型**: 防御措施(示例)\n\n## 文档陈述\n\n"
                                + "- 预编译语句使参数与 SQL 结构分离, 注入 payload 仅作为字面值。\n  > " + evidence + "\n\n## 关联知识\n\nSQL注入",
                        "entityRefs", List.of("参数化查询", "SQL注入")));
        int created = 0;
        for (Map<String, Object> data : pages) {
            WikiPage page = new WikiPage();
            page.setKnowledgeBaseId(knowledgeBaseId);
            page.setTitle(str(data.get("title")));
            page.setPageType(str(data.get("pageType")));
            page.setSummary(str(data.get("summary")));
            page.setContentMd(str(data.get("contentMd")));
            page.setStatus(Constants.WIKI_PUBLISHED);
            page.setTags(JsonUtil.toJson(List.of("sample")));
            page.setEntityRefs(JsonUtil.toJson(listVal(data.get("entityRefs"))));
            page.setVersion(1);
            page.setGeneratedBy("sample_import");
            page.setSourceCount(0);
            pageMapper.insert(page);
            WikiPageVersion version = new WikiPageVersion();
            version.setPageId(page.getId());
            version.setVersion(1);
            version.setTitle(page.getTitle());
            version.setSummary(page.getSummary());
            version.setContentMd(page.getContentMd());
            version.setChangeSummary("示例数据导入");
            version.setSourcesSnapshot(JsonUtil.toJson(List.of()));
            version.setCreatedBy(userId);
            versionMapper.insert(version);
            indexQuietly(page);
            created++;
        }
        relinkPages(knowledgeBaseId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("pagesCreated", created);
        result.put("sample", true);
        result.put("note", "示例 Wiki 页面(公开安全常识, 明确标注, 可删除)");
        auditService.record("wiki_create", "kb", String.valueOf(knowledgeBaseId),
                Map.of("sample", true, "pages", created));
        return result;
    }

    // ------------------------------------------------------------------

    private Document requireDocument(long documentId, long knowledgeBaseId) {
        Document doc = documentMapper.selectById(documentId);
        if (doc == null || doc.getKnowledgeBaseId() != knowledgeBaseId) {
            throw new BusinessException(404, "文档不存在或不属于该知识库");
        }
        return doc;
    }

    /** 按文档反查知识库ID(更新目标页面缺失时的降级新建路径)。 */
    private long documentId2Kb(long documentId) {
        Document doc = documentMapper.selectById(documentId);
        if (doc == null) {
            throw new BusinessException(404, "文档不存在: " + documentId);
        }
        return doc.getKnowledgeBaseId();
    }

    private WikiPage requirePage(long pageId) {
        WikiPage page = pageMapper.selectById(pageId);
        if (page == null) {
            throw new BusinessException(404, "Wiki 页面不存在");
        }
        return page;
    }

    /** 编译产物状态 → 页面状态(python 侧未给时默认 NEEDS_REVIEW, 保守)。 */
    private String pageStatus(Map<String, Object> data) {
        String status = str(data.get("status")).toUpperCase();
        return switch (status) {
            case "PUBLISHED", "NEEDS_REVIEW", "CONFLICT", "DRAFT" -> status;
            default -> Constants.WIKI_NEEDS_REVIEW;
        };
    }

    /** 实体引用合并(编译产物 entityRefs 为字符串数组; 静态类型取 List<?> 避免 lambda 桥接强转)。 */
    private List<String> mergeRefs(String existingJson, List<?> newRefs) {
        Set<String> merged = new java.util.LinkedHashSet<>(parseStringList(existingJson));
        if (newRefs != null) {
            newRefs.forEach(r -> merged.add(str(r)));
        }
        return merged.stream().limit(24).toList();
    }

    private List<String> parseStringList(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return JsonUtil.fromJson(json,
                    new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {
                    });
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<Long> parseLongList(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return JsonUtil.fromJson(json,
                    new com.fasterxml.jackson.core.type.TypeReference<List<Long>>() {
                    });
        } catch (Exception e) {
            return List.of();
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listVal(Object value) {
        if (value instanceof List<?> list) {
            return (List<Map<String, Object>>) (List<?>) list;
        }
        return List.of();
    }

    private LambdaQueryWrapper<WikiPage> pagesOf(long knowledgeBaseId) {
        LambdaQueryWrapper<WikiPage> wrapper = new LambdaQueryWrapper<>();
        if (knowledgeBaseId > 0) {
            wrapper.eq(WikiPage::getKnowledgeBaseId, knowledgeBaseId);
        }
        return wrapper;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String defaultStr(Object value, String fallback) {
        String s = str(value);
        return s.isBlank() ? fallback : s;
    }

    private static int intVal(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }

    private static Long longVal(Object value) {
        return value instanceof Number n ? n.longValue() : null;
    }

    private static String abbreviate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() > max ? s.substring(0, max) : s;
    }
}
