package com.cyberrag.controller;

import com.cyberrag.config.AppProperties;
import com.cyberrag.service.GraphService;
import com.cyberrag.service.WikiService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 内部服务接口(rag-service → Java): 图谱邻域查询 / Wiki 页面查询。
 *
 * 认证: X-Internal-Token 与 rag-service 共享令牌; 令牌已配置时必须匹配(401 拒绝),
 * 未配置时放行(本地开发)——与 rag-service verify_internal_token 语义对称。
 * 路径不在 /api/** 下, 不经过 JWT 拦截器。
 */
@Slf4j
@Tag(name = "内部服务接口")
@RestController
@RequestMapping("/internal")
@RequiredArgsConstructor
public class InternalController {

    private final GraphService graphService;
    private final WikiService wikiService;
    private final AppProperties properties;

    @Operation(summary = "图谱邻域查询(图增强检索)")
    @PostMapping("/graph/lookup")
    public ResponseEntity<Map<String, Object>> graphLookup(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestBody Map<String, Object> body) {
        ResponseEntity<Void> auth = checkToken(token);
        if (auth != null) {
            return ResponseEntity.status(auth.getStatusCode()).build();
        }
        List<Long> kbIds = longList(body.get("knowledge_base_ids"));
        @SuppressWarnings("unchecked")
        List<String> entities = (List<String>) body.getOrDefault("entities", List.of());
        int depth = intVal(body.get("depth"), 1);
        int maxNodes = intVal(body.get("max_nodes"), 60);
        return ResponseEntity.ok(graphService.lookup(kbIds, entities, depth, maxNodes));
    }

    @Operation(summary = "Wiki 页面批量查询(引用回溯)")
    @PostMapping("/wiki/pages")
    public ResponseEntity<List<Map<String, Object>>> wikiPages(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestBody Map<String, Object> body) {
        ResponseEntity<Void> auth = checkToken(token);
        if (auth != null) {
            return ResponseEntity.status(auth.getStatusCode()).build();
        }
        List<Long> pageIds = longList(body.get("page_ids"));
        List<Map<String, Object>> pages = pageIds.stream()
                .<Map<String, Object>>mapMulti((id, consumer) -> {
                    try {
                        consumer.accept(wikiService.detail(id));
                    } catch (Exception e) {
                        log.debug("内部 Wiki 查询失败(跳过): pageId={}, {}", id, e.getMessage());
                    }
                })
                .toList();
        return ResponseEntity.ok(pages);
    }

    /** 令牌校验: 已配置令牌时必须匹配; 未配置时放行(与 Python 侧语义对称)。 */
    private ResponseEntity<Void> checkToken(String token) {
        String expected = properties.getRag().getInternalToken();
        if (!expected.isEmpty() && !expected.equals(token)) {
            log.warn("内部接口认证失败(X-Internal-Token 不匹配), 已拒绝");
            return ResponseEntity.status(401).build();
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<Long> longList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return ((List<Object>) list).stream()
                .map(v -> v instanceof Number n ? n.longValue() : null)
                .filter(v -> v != null)
                .toList();
    }

    private static int intVal(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }
}
