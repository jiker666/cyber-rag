package com.cyberrag.service;

import com.cyberrag.BaseTest;
import com.cyberrag.common.constants.Constants;
import com.cyberrag.common.exception.BusinessException;
import com.cyberrag.dto.agent.AgentResearchRequest;
import com.cyberrag.entity.AgentTask;
import com.cyberrag.entity.AgentTaskEvent;
import com.cyberrag.mapper.AgentTaskEventMapper;
import com.cyberrag.mapper.AgentTaskMapper;
import com.cyberrag.security.AuthContext;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.doAnswer;

/**
 * Agent 研究任务服务测试: 事件流转发 / 非 delta 事件持久化 / 取消 / 权限。
 */
class AgentTaskServiceTest extends BaseTest {

    @Autowired
    private AgentTaskService agentTaskService;
    @Autowired
    private AgentTaskMapper taskMapper;
    @Autowired
    private AgentTaskEventMapper eventMapper;

    private AgentResearchRequest request(String question) {
        AgentResearchRequest request = new AgentResearchRequest();
        request.setQuestion(question);
        request.setKnowledgeBaseIds(List.of(1L));
        return request;
    }

    @Test
    void research_validates_question_and_kb() {
        BusinessException noQuestion = assertThrows(BusinessException.class,
                () -> agentTaskService.research(request(" ")));
        assertEquals(422, noQuestion.getCode());
        AgentResearchRequest noKb = request("什么是SQL注入?");
        noKb.setKnowledgeBaseIds(List.of());
        BusinessException e = assertThrows(BusinessException.class,
                () -> agentTaskService.research(noKb));
        assertEquals(422, e.getCode());
    }

    @Test
    void research_streams_persists_events_and_final_result() {
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            java.util.function.Consumer<Map<String, Object>> onEvent =
                    invocation.getArgument(1);
            onEvent.accept(Map.of("task_id", "t-1", "event_type", "task_start",
                    "node_name", "", "status", "running", "summary", "任务开始"));
            onEvent.accept(Map.of("task_id", "t-1", "event_type", "node_start",
                    "node_name", "planner", "status", "running", "summary", "规划中"));
            onEvent.accept(Map.of("task_id", "t-1", "event_type", "delta",
                    "node_name", "answer_generator", "status", "running",
                    "summary", "生成中", "data", Map.of("text", "片段")));
            onEvent.accept(Map.of("task_id", "t-1", "event_type", "node_done",
                    "node_name", "planner", "status", "done", "duration_ms", 12,
                    "summary", "规划完成"));
            onEvent.accept(Map.of("task_id", "t-1", "event_type", "task_done",
                    "node_name", "", "status", "done", "summary", "任务完成",
                    "data", Map.of("result", Map.of(
                            "answer", "SQL注入是一种将恶意SQL插入查询参数的攻击",
                            "sources", List.of(),
                            "retrievedCount", 3,
                            "route", "AGENT_FULL",
                            "plan", Map.of("complexity", 4.2, "needsMultiHop", true),
                            "nodesExecuted", List.of("planner", "hybrid_retriever", "answer_generator"),
                            "totalTokens", 812,
                            "totalTime", 1200))));
            return null;
        }).when(ragServiceClient).agentResearchStream(anyMap(), any());

        SseEmitter emitter = agentTaskService.research(request("什么是SQL注入?"));
        assertNotNull(emitter);

        Awaitility.await().atMost(5, TimeUnit.SECONDS).untilAsserted(() -> {
            AgentTask task = taskMapper.selectOne(new LambdaQueryWrapper<AgentTask>()
                    .orderByDesc(AgentTask::getId).last("LIMIT 1"));
            assertEquals(Constants.AGENT_COMPLETED, task.getStatus());
            assertNotNull(task.getResult());
            assertTrue(task.getResult().contains("AGENT_FULL"));
            assertNotNull(task.getPlan());
        });

        AgentTask task = taskMapper.selectOne(new LambdaQueryWrapper<AgentTask>()
                .orderByDesc(AgentTask::getId).last("LIMIT 1"));
        List<AgentTaskEvent> events = eventMapper.selectList(
                new LambdaQueryWrapper<AgentTaskEvent>()
                        .eq(AgentTaskEvent::getTaskUuid, task.getTaskUuid())
                        .orderByAsc(AgentTaskEvent::getSeq));
        // 非 delta 事件全部落库, delta 不落库
        assertTrue(events.size() >= 4);
        assertTrue(events.stream().noneMatch(e -> "delta".equals(e.getEventType())));
        assertTrue(events.stream().anyMatch(e -> "task_start".equals(e.getEventType())));
        assertTrue(events.stream().anyMatch(e -> "task_done".equals(e.getEventType())));
        // 事件序号连续且携带节点与摘要
        for (int i = 0; i < events.size(); i++) {
            assertEquals(i, events.get(i).getSeq());
        }
        // 详情回放: 任务 + 轨迹事件
        Map<String, Object> detail = agentTaskService.detail(task.getId());
        assertEquals(task.getId(), ((AgentTask) detail.get("task")).getId());
        assertFalse(((List<?>) detail.get("events")).isEmpty());
    }

    @Test
    void research_marks_failed_when_upstream_stream_interrupts() {
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            java.util.function.Consumer<Map<String, Object>> onEvent =
                    invocation.getArgument(1);
            onEvent.accept(Map.of("task_id", "t-2", "event_type", "task_start",
                    "status", "running", "summary", "任务开始"));
            // 未发送终态事件即断开
            return null;
        }).when(ragServiceClient).agentResearchStream(anyMap(), any());

        agentTaskService.research(request("Log4Shell 的利用链是什么?"));
        Awaitility.await().atMost(5, TimeUnit.SECONDS).untilAsserted(() -> {
            AgentTask task = taskMapper.selectOne(new LambdaQueryWrapper<AgentTask>()
                    .orderByDesc(AgentTask::getId).last("LIMIT 1"));
            assertEquals(Constants.AGENT_FAILED, task.getStatus());
            assertEquals("上游流意外中断", task.getErrorMsg());
        });
    }

    @Test
    void cancel_flags_running_task_and_stops_stream() {
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            java.util.function.Consumer<Map<String, Object>> onEvent =
                    invocation.getArgument(1);
            onEvent.accept(Map.of("task_id", "t-3", "event_type", "task_start",
                    "status", "running", "summary", "任务开始"));
            // 取消后到达的事件: 不应再转发/落库
            try {
                Thread.sleep(200);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            onEvent.accept(Map.of("task_id", "t-3", "event_type", "node_done",
                    "node_name", "planner", "status", "done", "summary", "不应出现"));
            onEvent.accept(Map.of("task_id", "t-3", "event_type", "task_done",
                    "status", "done", "summary", "不应出现"));
            return null;
        }).when(ragServiceClient).agentResearchStream(anyMap(), any());

        AgentResearchRequest withId = request("分析CVE-2021-44228的缓解措施");
        withId.setTaskId("cancel-flow-0001");
        agentTaskService.research(withId);
        AgentTask task = taskMapper.selectOne(new LambdaQueryWrapper<AgentTask>()
                .eq(AgentTask::getTaskUuid, "cancel-flow-0001"));
        assertNotNull(task);

        Awaitility.await().atMost(5, TimeUnit.SECONDS).until(() -> {
            AgentTask t = taskMapper.selectById(task.getId());
            return t != null && "RUNNING".equals(t.getStatus());
        });
        assertTrue(agentTaskService.cancel(task.getId()));
        // 重复取消或对已终结任务取消返回 false
        Awaitility.await().atMost(5, TimeUnit.SECONDS).until(() -> {
            AgentTask t = taskMapper.selectById(task.getId());
            return t != null && "CANCELLED".equals(t.getStatus());
        });
        assertFalse(agentTaskService.cancel(task.getId()));
        // 取消边界后的事件被丢弃
        List<AgentTaskEvent> events = eventMapper.selectList(
                new LambdaQueryWrapper<AgentTaskEvent>()
                        .eq(AgentTaskEvent::getTaskUuid, "cancel-flow-0001"));
        assertTrue(events.stream().anyMatch(e -> "task_cancelled".equals(e.getEventType())));
        assertTrue(events.stream().noneMatch(e -> "不应出现".equals(e.getSummary())));
    }

    @Test
    void detail_enforces_owner_permission() {
        AgentTask task = new AgentTask();
        task.setTaskUuid("perm-check-0001");
        task.setUserId(1L);
        task.setQuestion("权限校验问题");
        task.setStatus(Constants.AGENT_COMPLETED);
        taskMapper.insert(task);
        // 管理员(BaseTest 默认)可见
        assertNotNull(agentTaskService.detail(task.getId()));
        // 普通用户不可见他人任务
        AuthContext.set(new AuthContext.CurrentUser(2L, "user", "演示用户", 2L, "USER"));
        BusinessException e = assertThrows(BusinessException.class,
                () -> agentTaskService.detail(task.getId()));
        assertEquals(403, e.getCode());
        BusinessException cancelDenied = assertThrows(BusinessException.class,
                () -> agentTaskService.cancel(task.getId()));
        assertEquals(403, cancelDenied.getCode());
    }

    @Test
    void pageTasks_scopes_normal_user_to_own_tasks() {
        AgentTask mine = new AgentTask();
        mine.setTaskUuid("scope-mine-0001");
        mine.setUserId(1L);
        mine.setQuestion("管理员的问题");
        mine.setStatus(Constants.AGENT_COMPLETED);
        taskMapper.insert(mine);
        AgentTask others = new AgentTask();
        others.setTaskUuid("scope-other-0001");
        others.setUserId(2L);
        others.setQuestion("其他用户的问题");
        others.setStatus(Constants.AGENT_COMPLETED);
        taskMapper.insert(others);

        // 管理员可见全部
        assertTrue(agentTaskService.pageTasks(1, 50, null).getRecords().size() >= 2);
        // 普通用户仅见自己的
        AuthContext.set(new AuthContext.CurrentUser(2L, "user", "演示用户", 2L, "USER"));
        var records = agentTaskService.pageTasks(1, 50, null).getRecords();
        assertTrue(records.size() >= 1);
        assertTrue(records.stream().allMatch(t -> t.getUserId() == 2L));
    }
}
