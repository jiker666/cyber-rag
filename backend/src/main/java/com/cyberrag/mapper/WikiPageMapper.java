package com.cyberrag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cyberrag.entity.WikiPage;
import org.apache.ibatis.annotations.Mapper;

/**
 * WikiPage 表 Mapper。
 */
@Mapper
public interface WikiPageMapper extends BaseMapper<WikiPage> {
}
