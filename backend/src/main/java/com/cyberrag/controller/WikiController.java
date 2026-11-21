package com.cyberrag.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.cyberrag.common.result.Result;
import com.cyberrag.dto.wiki.WikiPageUpdateRequest;
import com.cyberrag.entity.WikiCompileTask;
import com.cyberrag.entity.WikiPage;
import com.cyberrag.entity.WikiPageVersion;
import com.cyberrag.security.AuthContext;
import com.cyberrag.security.RequireAdmin;
import com.cyberrag.service.WikiService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Wiki 知识工坊接口: 编译任务 / 页面浏览编辑审核 / 版本 / 检索。
 */
@Tag(name = "Wiki 知识工坊")
@RestController
@RequestMapping("/api/wiki")
@RequiredArgsConstructor
public class WikiController {

    private final WikiService wikiService;

    @Operation(summary = "触发文档知识编译(异步)")
    @PostMapping("/compile/{documentId}")
    public Result<WikiCompileTask> compile(@PathVariable long documentId,
                                           @RequestParam long kbId) {
        return Result.success(wikiService.compileAsync(kbId, documentId, AuthContext.getUserId()));
    }

    @Operation(summary = "编译任务历史")
    @GetMapping("/tasks")
    public Result<IPage<WikiCompileTask>> tasks(@RequestParam(defaultValue = "1") long page,
                                                @RequestParam(defaultValue = "10") long size,
                                                @RequestParam(defaultValue = "0") long kbId) {
        return Result.success(wikiService.pageTasks(page, size, kbId));
    }

    @Operation(summary = "页面分页")
    @GetMapping("/pages")
    public Result<IPage<WikiPage>> pages(@RequestParam(defaultValue = "1") long page,
                                         @RequestParam(defaultValue = "10") long size,
                                         @RequestParam(defaultValue = "0") long kbId,
                                         @RequestParam(required = false) String keyword,
                                         @RequestParam(required = false) String status,
                                         @RequestParam(required = false) String pageType) {
        return Result.success(wikiService.pagePages(page, size, kbId, keyword, status, pageType));
    }

    @Operation(summary = "页面详情(含证据引用)")
    @GetMapping("/pages/{pageId}")
    public Result<Map<String, Object>> detail(@PathVariable long pageId) {
        return Result.success(wikiService.detail(pageId));
    }

    @Operation(summary = "版本历史")
    @GetMapping("/pages/{pageId}/versions")
    public Result<List<WikiPageVersion>> versions(@PathVariable long pageId) {
        return Result.success(wikiService.versions(pageId));
    }

    @Operation(summary = "人工编辑页面(生成新版本)")
    @PutMapping("/pages/{pageId}")
    public Result<WikiPage> update(@PathVariable long pageId,
                                   @RequestBody WikiPageUpdateRequest request) {
        return Result.success(wikiService.updatePage(pageId, request, AuthContext.getUserId()));
    }

    @Operation(summary = "审核页面(approve/reject)")
    @PostMapping("/pages/{pageId}/review")
    public Result<WikiPage> review(@PathVariable long pageId,
                                   @RequestParam boolean approve) {
        return Result.success(wikiService.review(pageId, approve, AuthContext.getUserId()));
    }

    @Operation(summary = "回滚到历史版本")
    @PostMapping("/pages/{pageId}/restore/{versionId}")
    public Result<WikiPage> restore(@PathVariable long pageId, @PathVariable long versionId) {
        return Result.success(wikiService.restoreVersion(pageId, versionId, AuthContext.getUserId()));
    }

    @Operation(summary = "删除页面")
    @RequireAdmin
    @DeleteMapping("/pages/{pageId}")
    public Result<Void> delete(@PathVariable long pageId) {
        wikiService.deletePage(pageId);
        return Result.success();
    }

    @Operation(summary = "Wiki 语义检索")
    @PostMapping("/search")
    public Result<List<Map<String, Object>>> search(@RequestBody Map<String, Object> body) {
        @SuppressWarnings("unchecked")
        List<Long> kbIds = (List<Long>) body.getOrDefault("knowledgeBaseIds", List.of());
        String query = String.valueOf(body.getOrDefault("query", ""));
        int topK = body.get("topK") instanceof Number n ? n.intValue() : 5;
        return Result.success(wikiService.search(kbIds, query, topK));
    }

    @Operation(summary = "Wiki 统计")
    @GetMapping("/stats")
    public Result<Map<String, Object>> stats(@RequestParam(defaultValue = "0") long kbId) {
        return Result.success(wikiService.stats(kbId));
    }

    @Operation(summary = "导入示例页面(仅空库, 明确标注)")
    @PostMapping("/sample-import")
    public Result<Map<String, Object>> importSample(@RequestParam long kbId) {
        return Result.success(wikiService.importSample(kbId, AuthContext.getUserId()));
    }
}
