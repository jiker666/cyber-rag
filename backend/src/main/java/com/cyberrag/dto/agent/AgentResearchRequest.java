package com.cyberrag.dto.agent;

import lombok.Data;

import java.util.List;

/** Agent 研究工作流请求(SSE 流式)。 */
@Data
public class AgentResearchRequest {
    private String taskId;
    private String question;
    private List<Long> knowledgeBaseIds;
    /** agentic(完整多节点) / fast(强制快速路径) */
    private String mode = "agentic";
    private List<HistoryMsg> history;
    private Boolean wiki;
    private Boolean graph;

    @Data
    public static class HistoryMsg {
        private String role;
        private String content;
    }
}
