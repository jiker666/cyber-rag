package com.cyberrag.api;

import com.cyberrag.BaseTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 内部服务接口测试: X-Internal-Token 双向认证语义(已配置必须匹配, 未配置放行)
 * 与 CYBERRAG X 统计扩展接口。
 */
class InternalApiTest extends BaseTest {

    @Autowired
    private WebApplicationContext context;

    private MockMvc mvc() {
        return MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void graph_lookup_rejects_missing_or_wrong_token() throws Exception {
        // 测试配置 app.rag.internal-token=test-token → 必须匹配
        mvc().perform(post("/internal/graph/lookup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"knowledge_base_ids\":[1],\"entities\":[\"SQL注入\"]}"))
                .andExpect(status().isUnauthorized());
        mvc().perform(post("/internal/graph/lookup")
                        .header("X-Internal-Token", "wrong-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"knowledge_base_ids\":[1],\"entities\":[\"SQL注入\"]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void graph_lookup_accepts_valid_token() throws Exception {
        mvc().perform(post("/internal/graph/lookup")
                        .header("X-Internal-Token", "test-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"knowledge_base_ids\":[1],\"entities\":[\"SQL注入\"],\"depth\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entities").isArray())
                .andExpect(jsonPath("$.truncated").value(false));
    }

    @Test
    void wiki_pages_endpoint_requires_token_and_returns_map() throws Exception {
        mvc().perform(post("/internal/wiki/pages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"page_ids\":[1,2]}"))
                .andExpect(status().isUnauthorized());
        // 不存在的页面 ID: mapMulti 跳过失败, 返回空数组而非 500
        mvc().perform(post("/internal/wiki/pages")
                        .header("X-Internal-Token", "test-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"page_ids\":[9999]}"))
                .andExpect(status().isOk());
    }

    @Test
    void stats_x_overview_and_activity_exposed() throws Exception {
        when(ragServiceClient.health()).thenReturn(true);
        // 登录获取 JWT(统计接口在 /api/** 拦截器保护下)
        String body = mvc().perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"admin123\"}"))
                .andReturn().getResponse().getContentAsString();
        String token = com.fasterxml.jackson.databind.json.JsonMapper.builder()
                .build().readTree(body).path("data").path("token").asText();

        mvc().perform(get("/api/stats/x-overview").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.wikiPageCount").isNumber())
                .andExpect(jsonPath("$.data.graphEntityCount").isNumber())
                .andExpect(jsonPath("$.data.agentTaskCount").isNumber())
                .andExpect(jsonPath("$.data.aiServiceUp").value(true));
        mvc().perform(get("/api/stats/activity").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").isArray());
    }
}
