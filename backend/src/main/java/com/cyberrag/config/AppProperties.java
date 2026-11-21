package com.cyberrag.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 应用自定义配置(均由环境变量注入)。
 */
@Data
@Component
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private Rag rag = new Rag();
    private Jwt jwt = new Jwt();
    private Upload upload = new Upload();
    private Wiki wiki = new Wiki();

    @Data
    public static class Rag {
        /** Python RAG 服务地址 */
        private String serviceUrl = "http://127.0.0.1:8000";
        /** 内部通信令牌 */
        private String internalToken = "";
    }

    @Data
    public static class Jwt {
        private String secret;
        private long expireHours = 24;
    }

    @Data
    public static class Upload {
        private String dir = "./data/uploads";
        private int maxSizeMb = 20;
    }

    @Data
    public static class Wiki {
        /** 文档入库完成后自动触发知识编译 */
        private boolean autoCompile = true;
        /** 知识编译是否使用 LLM 增强(关闭则纯规则, 页面标记待审核) */
        private boolean compileUseLlm = true;
    }
}
