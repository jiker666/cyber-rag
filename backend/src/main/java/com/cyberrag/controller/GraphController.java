package com.cyberrag.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.cyberrag.common.result.Result;
import com.cyberrag.entity.GraphEntity;
import com.cyberrag.security.AuthContext;
import com.cyberrag.security.RequireAdmin;
import com.cyberrag.service.GraphService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 知识图谱接口: 可视化子图 / 实体检索 / 统计 / 示例导入 / 清空。
 */
@Tag(name = "知识图谱")
@RestController
@RequestMapping("/api/graph")
@RequiredArgsConstructor
public class GraphController {

    private final GraphService graphService;

    @Operation(summary = "图谱可视化子图(有限深度遍历)")
    @GetMapping("/overview")
    public Result<Map<String, Object>> overview(@RequestParam long kbId,
                                                @RequestParam(required = false) String focus,
                                                @RequestParam(defaultValue = "1") int depth,
                                                @RequestParam(defaultValue = "60") int maxNodes) {
        return Result.success(graphService.overview(kbId, focus, depth, maxNodes));
    }

    @Operation(summary = "实体分页")
    @GetMapping("/entities")
    public Result<IPage<GraphEntity>> entities(@RequestParam(defaultValue = "1") long page,
                                               @RequestParam(defaultValue = "20") long size,
                                               @RequestParam(defaultValue = "0") long kbId,
                                               @RequestParam(required = false) String keyword,
                                               @RequestParam(required = false) String entityType) {
        return Result.success(graphService.pageEntities(page, size, kbId, keyword, entityType));
    }

    @Operation(summary = "实体详情与邻接关系")
    @GetMapping("/entities/{entityId}")
    public Result<Map<String, Object>> entityDetail(@RequestParam long kbId,
                                                    @PathVariable long entityId) {
        return Result.success(graphService.entityDetail(kbId, entityId));
    }

    @Operation(summary = "图谱统计")
    @GetMapping("/stats")
    public Result<Map<String, Object>> stats(@RequestParam long kbId) {
        return Result.success(graphService.stats(kbId));
    }

    @Operation(summary = "导入示例图谱(仅空图谱, 明确标注)")
    @PostMapping("/sample-import")
    public Result<Map<String, Object>> importSample(@RequestParam long kbId,
                                                    @RequestParam(defaultValue = "false") boolean force) {
        return Result.success(graphService.importSample(kbId, AuthContext.getUserId(), force));
    }

    @Operation(summary = "清空知识库图谱")
    @RequireAdmin
    @DeleteMapping("/{kbId}")
    public Result<Integer> clear(@PathVariable long kbId) {
        return Result.success(graphService.deleteByKnowledgeBase(kbId));
    }
}
