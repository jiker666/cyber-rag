package com.cyberrag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** Wiki 证据引用: 页面结论 → 原始文档块的可追溯绑定。 */
@Data
@TableName("wiki_source_ref")
public class WikiSourceRef {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long pageId;
    private Long versionId;
    private Long documentId;
    private Integer chunkIndex;
    private Integer pageNo;
    private String evidenceText;
    private LocalDateTime createdAt;
}
