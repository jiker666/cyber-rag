package com.cyberrag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cyberrag.entity.AuditLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * AuditLog 表 Mapper。
 */
@Mapper
public interface AuditLogMapper extends BaseMapper<AuditLog> {
}
