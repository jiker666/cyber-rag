package com.cyberrag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 图谱关系: 全部绑定文档证据, 无证据关系拒绝入库。 */
@Data
@TableName("graph_relation")
public class GraphRelation {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long knowledgeBaseId;
    private Long sourceEntityId;
    private Long targetEntityId;
    private String relationType;
    private Long evidenceDocumentId;
    private Integer evidenceChunkIndex;
    private String evidenceText;
    /** rule / llm / sample_import */
    private String extractionMethod;
    private BigDecimal confidence;
    private Integer reviewed;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    @TableLogic
    private Integer deleted;
}
