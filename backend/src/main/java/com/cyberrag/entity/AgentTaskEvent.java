package com.cyberrag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** Agent 任务事件: 执行轨迹持久化(delta 流式增量不入库), 供时间线回放。 */
@Data
@TableName("agent_task_event")
public class AgentTaskEvent {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String taskUuid;
    private Integer seq;
    private String nodeName;
    /** task_start / node_start / node_done / node_error / citation_warning / task_done / task_failed / task_cancelled */
    private String eventType;
    private String status;
    private String summary;
    private String data;
    private Integer durationMs;
    private LocalDateTime createdAt;
}
