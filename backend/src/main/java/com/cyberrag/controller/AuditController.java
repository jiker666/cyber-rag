package com.cyberrag.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.cyberrag.common.result.Result;
import com.cyberrag.entity.AuditLog;
import com.cyberrag.security.RequireAdmin;
import com.cyberrag.service.AuditService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审计日志接口(仅管理员)。
 */
@Tag(name = "审计日志")
@RestController
@RequestMapping("/api/admin/audit")
@RequiredArgsConstructor
@RequireAdmin
public class AuditController {

    private final AuditService auditService;

    @Operation(summary = "审计日志分页")
    @GetMapping
    public Result<IPage<AuditLog>> page(@RequestParam(defaultValue = "1") long page,
                                        @RequestParam(defaultValue = "20") long size,
                                        @RequestParam(required = false) Long userId,
                                        @RequestParam(required = false) String action) {
        return Result.success(auditService.page(page, size, userId, action));
    }
}
