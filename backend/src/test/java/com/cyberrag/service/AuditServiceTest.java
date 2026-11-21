package com.cyberrag.service;

import com.cyberrag.BaseTest;
import com.cyberrag.entity.AuditLog;
import com.cyberrag.mapper.AuditLogMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审计日志服务测试: 落库 / 详情截断 / 过滤查询 / 异步线程安全。
 */
class AuditServiceTest extends BaseTest {

    @Autowired
    private AuditService auditService;
    @Autowired
    private AuditLogMapper auditLogMapper;

    @Test
    void record_persists_user_action_and_detail() {
        auditService.record("wiki_compile", "document", "42",
                Map.of("kb", 1, "pagesCreated", 3), "task-99");
        AuditLog log = auditLogMapper.selectOne(new LambdaQueryWrapper<AuditLog>()
                .eq(AuditLog::getAction, "wiki_compile")
                .eq(AuditLog::getRequestId, "task-99"));
        assertNotNull(log);
        assertEquals("42", log.getTargetId());
        assertEquals("document", log.getTargetType());
        // 操作人来自当前登录上下文
        assertEquals(1L, log.getUserId());
        assertEquals("admin", log.getUsername());
        assertTrue(log.getDetail().contains("pagesCreated"));
    }

    @Test
    void record_truncates_oversized_detail() {
        auditService.record("config_change", "config", "1",
                Map.of("payload", "x".repeat(10_000)));
        AuditLog log = auditLogMapper.selectOne(new LambdaQueryWrapper<AuditLog>()
                .eq(AuditLog::getAction, "config_change"));
        assertNotNull(log);
        assertTrue(log.getDetail().length() <= 4000);
    }

    @Test
    void record_never_throws_on_bad_detail() {
        // detail 序列化失败(如无法序列化的对象)也不应抛出——审计是旁路, 不阻塞业务主流程
        assertDoesNotThrow(() -> auditService.record("user_manage", "user", "2", new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("boom");
            }
        }));
    }

    @Test
    void page_filters_by_action() {
        auditService.record("agent_run", "task", "uuid-a", Map.of("mode", "agentic"));
        auditService.record("agent_cancel", "task", "uuid-a", Map.of());
        var all = auditService.page(1, 50, null, null);
        assertTrue(all.getRecords().size() >= 2);
        var filtered = auditService.page(1, 50, null, "agent_cancel");
        assertTrue(filtered.getRecords().stream()
                .allMatch(l -> "agent_cancel".equals(l.getAction())));
    }
}
