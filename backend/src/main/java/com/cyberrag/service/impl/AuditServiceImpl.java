package com.cyberrag.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cyberrag.entity.AuditLog;
import com.cyberrag.mapper.AuditLogMapper;
import com.cyberrag.security.AuthContext;
import com.cyberrag.service.AuditService;
import com.cyberrag.util.JsonUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 审计日志实现: 落库失败仅告警(审计是旁路, 不阻断业务)。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditServiceImpl implements AuditService {

    private final AuditLogMapper auditLogMapper;

    @Override
    public void record(String action, String targetType, String targetId, Object detail) {
        record(action, targetType, targetId, detail, null);
    }

    @Override
    public void record(String action, String targetType, String targetId, Object detail, String requestId) {
        try {
            AuditLog entry = new AuditLog();
            entry.setAction(action);
            entry.setTargetType(targetType);
            entry.setTargetId(targetId == null ? null : targetId.length() > 64
                    ? targetId.substring(0, 64) : targetId);
            entry.setRequestId(requestId);
            if (detail != null) {
                String json = JsonUtil.toJson(detail);
                entry.setDetail(json.length() > 4000 ? json.substring(0, 4000) : json);
            }
            AuthContext.CurrentUser user = AuthContext.get();
            if (user != null) {
                entry.setUserId(user.getUserId());
                entry.setUsername(user.getUsername());
            }
            entry.setIp(currentIp());
            auditLogMapper.insert(entry);
        } catch (Exception e) {
            log.warn("审计日志写入失败(action={}): {}", action, e.getMessage());
        }
    }

    @Override
    public IPage<AuditLog> page(long page, long size, Long userId, String action) {
        LambdaQueryWrapper<AuditLog> wrapper = new LambdaQueryWrapper<>();
        if (userId != null && userId > 0) {
            wrapper.eq(AuditLog::getUserId, userId);
        }
        if (StringUtils.hasText(action)) {
            wrapper.eq(AuditLog::getAction, action);
        }
        wrapper.orderByDesc(AuditLog::getId);
        return auditLogMapper.selectPage(new Page<>(page, size), wrapper);
    }

    private String currentIp() {
        try {
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
                String forwarded = attrs.getRequest().getHeader("X-Forwarded-For");
                if (StringUtils.hasText(forwarded)) {
                    return forwarded.split(",")[0].trim();
                }
                return attrs.getRequest().getRemoteAddr();
            }
        } catch (Exception ignored) {
            // 非请求线程无 IP
        }
        return null;
    }
}
