package com.cyberrag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** Agent 研究任务: 可观察/可取消的多阶段工作流。 */
@Data
@TableName("agent_task")
public class AgentTask {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 任务 UUID(SSE 事件关联键, 前端生成或服务端生成) */
    private String taskUuid;
    private Long userId;
    private Long conversationId;
    private Long knowledgeBaseId;
    private String question;
    /** fast / agentic */
    private String mode;
    private String plan;
    /** RUNNING / COMPLETED / FAILED / CANCELLED */
    private String status;
    private String nodesExecuted;
    private String result;
    private String errorMsg;
    private Integer totalMs;
    private Integer cancelRequested;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    @TableLogic
    private Integer deleted;
}
