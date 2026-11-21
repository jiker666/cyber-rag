package com.cyberrag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Wiki 知识页面(知识层): 由文档编译生成, 人工可审核修订。
 * JSON 列(tags/entityRefs/linkedPageIds)以字符串承载, 由服务层序列化。
 */
@Data
@TableName("wiki_page")
public class WikiPage {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long knowledgeBaseId;
    private String title;
    private String pageType;
    private String summary;
    private String contentMd;
    /** DRAFT / PUBLISHED / NEEDS_REVIEW / CONFLICT */
    private String status;
    private String tags;
    private String entityRefs;
    private String linkedPageIds;
    private Integer version;
    private Long compileTaskId;
    /** rule / llm / human */
    private String generatedBy;
    private Integer sourceCount;
    private Long createdBy;
    private Long reviewedBy;
    private LocalDateTime reviewedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    @TableLogic
    private Integer deleted;
}
