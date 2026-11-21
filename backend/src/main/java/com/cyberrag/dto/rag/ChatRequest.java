package com.cyberrag.dto.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 与 Python RAG 服务交互的 DTO(字段与 FastAPI 模型保持一致)。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatRequest {
    private String question;
    private List<Long> knowledgeBaseIds;
    private Integer topK;
    private Double temperature;
    private Double scoreThreshold;
    private Boolean enableReranker;
    private Integer rerankTopN;
    private String retrievalStrategy;
    private Integer historyWindow;
    private List<HistoryMsg> history;
    // ---- Adaptive RAG 开关(null = 跟随 rag-service 全局配置) ----
    private Boolean adaptive;
    private Boolean entityBoost;
    private Boolean rerankGating;
    private Boolean dynamicContext;
    private Boolean useCaches;
    // ---- CYBERRAG X 增强(null = 跟随全局配置) ----
    /** Wiki 语义检索增强 */
    private Boolean wiki;
    /** 知识图谱扩展增强 */
    private Boolean graph;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class HistoryMsg {
        private String role;
        private String content;
    }
}
