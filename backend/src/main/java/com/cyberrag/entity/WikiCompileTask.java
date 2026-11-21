package com.cyberrag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** Wiki 编译任务: 文档 → 页面/实体/关系 的流水线跟踪。 */
@Data
@TableName("wiki_compile_task")
public class WikiCompileTask {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long knowledgeBaseId;
    private Long documentId;
    /** PENDING / RUNNING / COMPLETED / FAILED */
    private String status;
    private Integer pagesCreated;
    private Integer pagesUpdated;
    private Integer entitiesCreated;
    private Integer relationsCreated;
    private String conflicts;
    private String result;
    private String errorMsg;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    @TableLogic
    private Integer deleted;
}
