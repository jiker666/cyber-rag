package com.cyberrag.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.cyberrag.common.result.Result;
import com.cyberrag.dto.agent.AgentResearchRequest;
import com.cyberrag.entity.AgentTask;
import com.cyberrag.service.AgentTaskService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

/**
 * Agent 研究工作流接口: SSE 流式执行 + 任务历史/详情/取消。
 */
@Tag(name = "Agent 研究工作流")
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentController {

    private final AgentTaskService agentTaskService;

    @Operation(summary = "启动研究任务(SSE 事件流)")
    @PostMapping(value = "/research", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter research(@RequestBody AgentResearchRequest request) {
        return agentTaskService.research(request);
    }

    @Operation(summary = "任务分页(本人, 管理员全部)")
    @GetMapping("/tasks")
    public Result<IPage<AgentTask>> tasks(@RequestParam(defaultValue = "1") long page,
                                          @RequestParam(defaultValue = "10") long size,
                                          @RequestParam(required = false) String status) {
        return Result.success(agentTaskService.pageTasks(page, size, status));
    }

    @Operation(summary = "任务详情(含执行轨迹)")
    @GetMapping("/tasks/{id}")
    public Result<Map<String, Object>> detail(@PathVariable long id) {
        return Result.success(agentTaskService.detail(id));
    }

    @Operation(summary = "取消任务(下一事件边界生效)")
    @PostMapping("/tasks/{id}/cancel")
    public Result<Boolean> cancel(@PathVariable long id) {
        return Result.success(agentTaskService.cancel(id));
    }
}
