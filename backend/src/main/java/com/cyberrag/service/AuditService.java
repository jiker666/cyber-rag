package com.cyberrag.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.cyberrag.entity.AuditLog;

/**
 * 审计日志服务: 关键操作结构化记录。
 * record 不抛异常(审计失败不阻塞业务主流程), 详情字段不得包含敏感凭据。
 */
public interface AuditService {

    /** 记录审计事件(操作人与 IP 从当前请求上下文提取, 异步线程中为空)。 */
    void record(String action, String targetType, String targetId, Object detail);

    /** 记录审计事件(显式指定关联请求/任务 ID)。 */
    void record(String action, String targetType, String targetId, Object detail, String requestId);

    /** 分页查询(管理员视图; userId/action 为可选过滤)。 */
    IPage<AuditLog> page(long page, long size, Long userId, String action);
}
