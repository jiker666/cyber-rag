package com.cyberrag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 图谱实体: CVE/CWE/PRODUCT/ATTACK_TECH/DEFENSE/DOCUMENT/WIKI_PAGE。 */
@Data
@TableName("graph_entity")
public class GraphEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long knowledgeBaseId;
    private String entityType;
    private String name;
    /** 归一化名称(小写去空白), 与 type + kb 共同唯一 */
    private String normalizedName;
    private String description;
    private String aliases;
    private Integer mentionCount;
    private BigDecimal avgConfidence;
    /** PENDING / APPROVED / REJECTED */
    private String reviewStatus;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    @TableLogic
    private Integer deleted;
}
