package com.cyberrag.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.cyberrag.dto.agent.AgentResearchRequest;
import com.cyberrag.entity.AgentTask;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/**
 * Agent 研究任务服务: SSE 流式执行 + 轨迹持久化 + 取消。
 */
public interface AgentTaskService {

    /** 启动研究任务(异步流式, 立即返回 SseEmitter)。 */
    SseEmitter research(AgentResearchRequest request);

    /** 我的任务分页(管理员可见全部)。 */
    IPage<AgentTask> pageTasks(long page, long size, String status);

    /** 任务详情(含执行轨迹事件)。 */
    Map<String, Object> detail(long id);

    /** 请求取消(下一事件边界生效)。 */
    boolean cancel(long id);
}
