package com.cyberrag.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cyberrag.common.constants.Constants;
import com.cyberrag.common.exception.BusinessException;
import com.cyberrag.dto.agent.AgentResearchRequest;
import com.cyberrag.entity.AgentTask;
import com.cyberrag.entity.AgentTaskEvent;
import com.cyberrag.integration.RagServiceClient;
import com.cyberrag.mapper.AgentTaskEventMapper;
import com.cyberrag.mapper.AgentTaskMapper;
import com.cyberrag.security.AuthContext;
import com.cyberrag.service.AgentTaskService;
import com.cyberrag.service.AuditService;
import com.cyberrag.util.JsonUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Agent 任务实现: 转发 rag-service 统一事件流, 持久化非 delta 事件供回放。
 *
 * 取消: cancel 置 cancel_requested=1, 工作线程在每个事件边界检查并终止转发
 * (上游流关闭即停止计费; 已产出的事件保留)。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentTaskServiceImpl implements AgentTaskService {

    private final AgentTaskMapper taskMapper;
    private final AgentTaskEventMapper eventMapper;
    private final RagServiceClient ragClient;
    private final AuditService auditService;

    private static final long STREAM_TIMEOUT_MS = 300_000L;

    /** Agent 流式工作线程(与 Tomcat 请求线程解耦) */
    private static final ExecutorService AGENT_EXECUTOR = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "agent-stream");
        t.setDaemon(true);
        return t;
    });

    @Override
    public SseEmitter research(AgentResearchRequest request) {
        if (request.getQuestion() == null || request.getQuestion().isBlank()) {
            throw new BusinessException(422, "研究问题不能为空");
        }
        if (request.getKnowledgeBaseIds() == null || request.getKnowledgeBaseIds().isEmpty()) {
            throw new BusinessException(422, "请至少选择一个知识库");
        }
        Long userId = AuthContext.getUserId();
        String taskUuid = StringUtils.hasText(request.getTaskId()) && request.getTaskId().length() <= 36
                ? request.getTaskId() : UUID.randomUUID().toString();

        AgentTask task = new AgentTask();
        task.setTaskUuid(taskUuid);
        task.setUserId(userId);
        task.setKnowledgeBaseId(request.getKnowledgeBaseIds().get(0));
        task.setQuestion(request.getQuestion().length() > 8000
                ? request.getQuestion().substring(0, 8000) : request.getQuestion());
        task.setMode("fast".equals(request.getMode()) ? "fast" : "agentic");
        task.setStatus(Constants.AGENT_RUNNING);
        task.setTotalMs(0);
        task.setCancelRequested(0);
        taskMapper.insert(task);

        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        emitter.onTimeout(() -> log.warn("Agent 流超时: task={}", taskUuid));
        emitter.onError(e -> log.warn("Agent 流异常: task={}, cause={}", taskUuid, e.getMessage()));

        Map<String, Object> payload = new HashMap<>();
        payload.put("taskId", taskUuid);
        payload.put("question", task.getQuestion());
        payload.put("knowledgeBaseIds", request.getKnowledgeBaseIds());
        payload.put("mode", task.getMode());
        payload.put("wiki", request.getWiki());
        payload.put("graph", request.getGraph());
        if (request.getHistory() != null && !request.getHistory().isEmpty()) {
            payload.put("history", request.getHistory());
        }
        long taskId = task.getId();

        AGENT_EXECUTOR.execute(() -> {
            long start = System.currentTimeMillis();
            // 事件序号(delta 事件转发但不入库, 其余事件落库)
            int[] seq = {0};
            boolean[] cancelled = {false};
            try {
                ragClient.agentResearchStream(payload, event -> {
                    // 取消检查: 每个事件边界检查一次(响应及时, 上游流随返回终止)
                    if (!cancelled[0] && isCancelRequested(taskId)) {
                        cancelled[0] = true;
                        persistEvent(taskUuid, seq[0]++, null, "task_cancelled", "cancelled",
                                "用户取消了任务", null, null);
                        sendEvent(emitter, Map.of(
                                "task_id", taskUuid, "event_type", "task_cancelled",
                                "node_name", "", "status", "cancelled",
                                "timestamp", LocalDateTime.now().toString(),
                                "duration_ms", (int) (System.currentTimeMillis() - start),
                                "summary", "用户取消了任务", "error", "", "data", Map.of()));
                        finishTask(taskId, Constants.AGENT_CANCELLED, "用户取消", (int) (System.currentTimeMillis() - start), null);
                        return;
                    }
                    if (cancelled[0]) {
                        return;
                    }
                    String eventType = String.valueOf(event.getOrDefault("event_type", ""));
                    forwardEvent(emitter, event);
                    if (!"delta".equals(eventType)) {
                        persistEvent(taskUuid, seq[0]++,
                                str(event.get("node_name")),
                                eventType,
                                str(event.get("status")),
                                abbreviate(str(event.get("summary")), 600),
                                event.containsKey("error") ? abbreviate(str(event.get("error")), 500) : null,
                                event.get("duration_ms") instanceof Number n ? n.intValue() : null);
                    }
                    switch (eventType) {
                        case "task_done" -> {
                            Object result = event.get("data") instanceof Map<?, ?> m ? m.get("result") : null;
                            Map<String, Object> brief = resultBrief(result);
                            finishTask(taskId, Constants.AGENT_COMPLETED, null,
                                    (int) (System.currentTimeMillis() - start), brief);
                            emitter.complete();
                        }
                        case "task_failed" -> {
                            finishTask(taskId, Constants.AGENT_FAILED,
                                    abbreviate(str(event.get("error")), 1000),
                                    (int) (System.currentTimeMillis() - start), null);
                            emitter.complete();
                        }
                        default -> {
                        }
                    }
                });
                // 流结束但未收到终态事件(上游异常断开): 兜底标记失败
                AgentTask current = taskMapper.selectById(taskId);
                if (current != null && Constants.AGENT_RUNNING.equals(current.getStatus())) {
                    finishTask(taskId, Constants.AGENT_FAILED, "上游流意外中断",
                            (int) (System.currentTimeMillis() - start), null);
                }
            } catch (Exception e) {
                log.error("Agent 任务执行失败: task={}", taskUuid, e);
                finishTask(taskId, Constants.AGENT_FAILED,
                        abbreviate(e.getMessage(), 1000),
                        (int) (System.currentTimeMillis() - start), null);
                sendEvent(emitter, Map.of(
                        "task_id", taskUuid, "event_type", "task_failed",
                        "node_name", "", "status", "error",
                        "timestamp", LocalDateTime.now().toString(),
                        "duration_ms", (int) (System.currentTimeMillis() - start),
                        "summary", "任务失败", "error", abbreviate(e.getMessage(), 300),
                        "data", Map.of()));
            } finally {
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                    // 已完成
                }
                auditService.record("agent_run", "task", taskUuid,
                        Map.of("question", abbreviate(task.getQuestion(), 100), "mode", task.getMode()),
                        String.valueOf(taskId));
            }
        });
        // 立即推送任务元信息(前端绑定 taskId)
        sendEvent(emitter, Map.of(
                "task_id", taskUuid, "event_type", "task_meta", "node_name", "", "status", "running",
                "timestamp", LocalDateTime.now().toString(), "duration_ms", 0,
                "summary", "任务已创建", "error", "",
                "data", Map.of("dbId", taskId, "mode", task.getMode())));
        return emitter;
    }

    @Override
    public IPage<AgentTask> pageTasks(long page, long size, String status) {
        LambdaQueryWrapper<AgentTask> wrapper = new LambdaQueryWrapper<>();
        if (!AuthContext.isAdmin()) {
            wrapper.eq(AgentTask::getUserId, AuthContext.getUserId());
        }
        if (StringUtils.hasText(status)) {
            wrapper.eq(AgentTask::getStatus, status.toUpperCase());
        }
        wrapper.orderByDesc(AgentTask::getId);
        return taskMapper.selectPage(new Page<>(page, size), wrapper);
    }

    @Override
    public Map<String, Object> detail(long id) {
        AgentTask task = taskMapper.selectById(id);
        if (task == null) {
            throw new BusinessException(404, "任务不存在");
        }
        if (!AuthContext.isAdmin() && !Objects.equals(task.getUserId(), AuthContext.getUserId())) {
            throw new BusinessException(403, "无权访问该任务");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("task", task);
        result.put("events", eventMapper.selectList(new LambdaQueryWrapper<AgentTaskEvent>()
                .eq(AgentTaskEvent::getTaskUuid, task.getTaskUuid())
                .orderByAsc(AgentTaskEvent::getSeq)));
        return result;
    }

    @Override
    public boolean cancel(long id) {
        AgentTask task = taskMapper.selectById(id);
        if (task == null) {
            throw new BusinessException(404, "任务不存在");
        }
        if (!AuthContext.isAdmin() && !Objects.equals(task.getUserId(), AuthContext.getUserId())) {
            throw new BusinessException(403, "无权操作该任务");
        }
        if (!Constants.AGENT_RUNNING.equals(task.getStatus())) {
            return false;
        }
        task.setCancelRequested(1);
        taskMapper.updateById(task);
        auditService.record("agent_cancel", "task", task.getTaskUuid(), Map.of());
        return true;
    }

    // ------------------------------------------------------------------

    private boolean isCancelRequested(long taskId) {
        AgentTask task = taskMapper.selectById(taskId);
        return task != null && task.getCancelRequested() != null && task.getCancelRequested() == 1;
    }

    private void persistEvent(String taskUuid, int seq, String nodeName, String eventType,
                              String status, String summary, String error, Integer durationMs) {
        try {
            AgentTaskEvent event = new AgentTaskEvent();
            event.setTaskUuid(taskUuid);
            event.setSeq(seq);
            event.setNodeName(nodeName);
            event.setEventType(eventType);
            event.setStatus(status);
            event.setSummary(summary);
            event.setData(null); // 统一不落 data(可能含检索内容, 保持事件表轻量)
            event.setDurationMs(durationMs);
            eventMapper.insert(event);
        } catch (Exception e) {
            log.warn("Agent 事件落库失败: task={}, seq={}, error={}", taskUuid, seq, e.getMessage());
        }
    }

    private void finishTask(long taskId, String status, String error, int totalMs, Map<String, Object> resultBrief) {
        try {
            AgentTask task = taskMapper.selectById(taskId);
            if (task == null) {
                return;
            }
            task.setStatus(status);
            task.setErrorMsg(error);
            task.setTotalMs(totalMs);
            if (resultBrief != null) {
                task.setResult(JsonUtil.toJson(resultBrief));
                task.setNodesExecuted(String.valueOf(resultBrief.get("nodesExecuted")));
                if (resultBrief.get("plan") != null) {
                    task.setPlan(JsonUtil.toJson(resultBrief.get("plan")));
                }
            }
            taskMapper.updateById(task);
        } catch (Exception e) {
            log.warn("Agent 任务收尾失败: task={}, error={}", taskId, e.getMessage());
        }
    }

    /** 最终结果摘要(完整答案随 result JSON 持久化, 供历史回放与对比)。 */
    private Map<String, Object> resultBrief(Object result) {
        Map<String, Object> brief = new LinkedHashMap<>();
        if (result instanceof Map<?, ?> m) {
            brief.put("answer", m.get("answer"));
            brief.put("sources", m.get("sources"));
            brief.put("sourceCount", m.get("retrievedCount"));
            brief.put("route", m.get("route"));
            brief.put("confidence", m.get("confidence"));
            brief.put("nodesExecuted", m.get("nodesExecuted"));
            brief.put("plan", m.get("plan"));
            brief.put("graphFacts", m.get("graphFacts"));
            brief.put("wikiHits", m.get("wikiHits"));
            brief.put("citationReport", m.get("citationReport"));
            brief.put("trace", m.get("trace"));
            brief.put("totalTime", m.get("totalTime"));
            brief.put("totalTokens", m.get("totalTokens"));
        }
        return brief;
    }

    private void forwardEvent(SseEmitter emitter, Map<String, Object> event) {
        sendEvent(emitter, event);
    }

    private void sendEvent(SseEmitter emitter, Map<String, Object> data) {
        try {
            emitter.send(SseEmitter.event().data(JsonUtil.toJson(data), MediaType.APPLICATION_JSON));
        } catch (Exception e) {
            log.warn("Agent SSE 推送失败(客户端可能已断开): {}", e.getMessage());
        }
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String abbreviate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() > max ? s.substring(0, max) : s;
    }
}
