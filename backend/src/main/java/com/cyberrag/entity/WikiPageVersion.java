package com.cyberrag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** Wiki 页面版本(不可变快照, 供历史对比与回滚)。 */
@Data
@TableName("wiki_page_version")
public class WikiPageVersion {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long pageId;
    private Integer version;
    private String title;
    private String summary;
    private String contentMd;
    private String changeSummary;
    private String sourcesSnapshot;
    private Long createdBy;
    private LocalDateTime createdAt;
}
