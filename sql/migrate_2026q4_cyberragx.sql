-- =====================================================================
-- CYBERRAG X 第五轮增量迁移: LLM Wiki / Knowledge Graph / Agentic RAG / Audit
-- 适用于已按 init.sql 建库的存量环境; 新库直接用最新 init.sql 即可。
-- 全部为新增表, 不修改/删除既有表, 不清空任何数据。 2026-10-29
-- =====================================================================

USE `cyber_rag`;

-- RAG 配置: Wiki / Graph 检索增强总开关(请求级参数可覆盖)
ALTER TABLE `rag_config`
    ADD COLUMN `wiki_enabled`  TINYINT NOT NULL DEFAULT 0
        COMMENT 'Wiki 语义检索增强: 0关 1开' AFTER `adaptive_enabled`,
    ADD COLUMN `graph_enabled` TINYINT NOT NULL DEFAULT 0
        COMMENT '知识图谱扩展增强: 0关 1开' AFTER `wiki_enabled`;

-- 评测任务: CYBERRAG X 变体实验开关(变体 B/C/D)
ALTER TABLE `evaluation_task`
    ADD COLUMN `wiki_enabled`  TINYINT DEFAULT NULL
        COMMENT '变体B: Wiki 语义检索增强' AFTER `use_caches`,
    ADD COLUMN `graph_enabled` TINYINT DEFAULT NULL
        COMMENT '变体C: 知识图谱扩展增强' AFTER `wiki_enabled`,
    ADD COLUMN `use_agent`     TINYINT DEFAULT NULL
        COMMENT '变体D: Agent 多节点工作流' AFTER `graph_enabled`;

-- ---------------------------------------------------------------------
-- Wiki 页面(知识层: 由文档编译生成, 人工可审核修订)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `wiki_page` (
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `knowledge_base_id` BIGINT       NOT NULL COMMENT '所属知识库ID',
    `title`             VARCHAR(200) NOT NULL COMMENT '页面标题',
    `page_type`         VARCHAR(32)  NOT NULL DEFAULT 'concept' COMMENT '类型: vulnerability/mitigation/technique/concept/overview',
    `summary`           VARCHAR(600) DEFAULT NULL COMMENT '摘要',
    `content_md`        MEDIUMTEXT   COMMENT 'Markdown 正文',
    `status`            VARCHAR(20)  NOT NULL DEFAULT 'DRAFT' COMMENT '状态: DRAFT/PUBLISHED/NEEDS_REVIEW/CONFLICT',
    `tags`              JSON         DEFAULT NULL COMMENT '标签数组',
    `entity_refs`       JSON         DEFAULT NULL COMMENT '关联图谱实体名数组',
    `linked_page_ids`   JSON         DEFAULT NULL COMMENT '双向关联页面ID数组',
    `version`           INT          NOT NULL DEFAULT 1 COMMENT '当前版本号',
    `compile_task_id`   BIGINT       DEFAULT NULL COMMENT '最近生成任务ID',
    `generated_by`      VARCHAR(16)  NOT NULL DEFAULT 'llm' COMMENT '生成方式: rule/llm/human',
    `source_count`      INT          NOT NULL DEFAULT 0 COMMENT '证据引用数',
    `created_by`        BIGINT       DEFAULT NULL COMMENT '创建人(系统生成为NULL)',
    `reviewed_by`       BIGINT       DEFAULT NULL COMMENT '审核人',
    `reviewed_at`       DATETIME     DEFAULT NULL COMMENT '审核时间',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`           TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除: 0否 1是',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_kb_title` (`knowledge_base_id`, `title`),
    KEY `idx_kb_type` (`knowledge_base_id`, `page_type`),
    KEY `idx_status` (`status`)
) ENGINE = InnoDB COMMENT ='Wiki 知识页面表';

-- ---------------------------------------------------------------------
-- Wiki 页面版本(不可变快照, 供历史/diff/回滚)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `wiki_page_version` (
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `page_id`           BIGINT       NOT NULL COMMENT '页面ID',
    `version`           INT          NOT NULL COMMENT '版本号',
    `title`             VARCHAR(200) NOT NULL COMMENT '该版本标题',
    `summary`           VARCHAR(600) DEFAULT NULL COMMENT '该版本摘要',
    `content_md`        MEDIUMTEXT   COMMENT '该版本正文快照',
    `change_summary`    VARCHAR(600) DEFAULT NULL COMMENT '变更摘要(AI 生成或人工填写)',
    `sources_snapshot`  JSON         DEFAULT NULL COMMENT '该版本证据引用快照',
    `created_by`        BIGINT       DEFAULT NULL COMMENT '创建人',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_page_version` (`page_id`, `version`),
    KEY `idx_page` (`page_id`)
) ENGINE = InnoDB COMMENT ='Wiki 页面版本表';

-- ---------------------------------------------------------------------
-- Wiki 证据引用(结论 → 原始文档块追溯)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `wiki_source_ref` (
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `page_id`           BIGINT       NOT NULL COMMENT 'Wiki 页面ID',
    `version_id`        BIGINT       DEFAULT NULL COMMENT '版本ID(空=当前版本)',
    `document_id`       BIGINT       NOT NULL COMMENT '来源文档ID',
    `chunk_index`       INT          NOT NULL DEFAULT 0 COMMENT '来源分块序号',
    `page_no`           INT          DEFAULT NULL COMMENT 'PDF 页码',
    `evidence_text`     TEXT         COMMENT '证据原文片段',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_page` (`page_id`),
    KEY `idx_document` (`document_id`)
) ENGINE = InnoDB COMMENT ='Wiki 证据引用表';

-- ---------------------------------------------------------------------
-- 图谱实体(CVE/CWE/组件/攻击技术/防御措施/文档/Wiki 页面)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `graph_entity` (
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `knowledge_base_id` BIGINT       NOT NULL COMMENT '所属知识库ID',
    `entity_type`       VARCHAR(32)  NOT NULL COMMENT '类型: CVE/CWE/PRODUCT/ATTACK_TECH/DEFENSE/DOCUMENT/WIKI_PAGE',
    `name`              VARCHAR(255) NOT NULL COMMENT '规范名称',
    `normalized_name`   VARCHAR(255) NOT NULL COMMENT '归一化名称(小写/去空白)用于去重',
    `description`       VARCHAR(600) DEFAULT NULL COMMENT '描述',
    `aliases`           JSON         DEFAULT NULL COMMENT '别名数组',
    `mention_count`     INT          NOT NULL DEFAULT 1 COMMENT '被证据提及次数',
    `avg_confidence`    DECIMAL(4,3) NOT NULL DEFAULT 0.800 COMMENT '平均置信度',
    `review_status`     VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT '审核: PENDING/APPROVED/REJECTED',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`           TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除: 0否 1是',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_kb_type_name` (`knowledge_base_id`, `entity_type`, `normalized_name`),
    KEY `idx_kb_type` (`knowledge_base_id`, `entity_type`),
    KEY `idx_name` (`normalized_name`)
) ENGINE = InnoDB COMMENT ='图谱实体表';

-- ---------------------------------------------------------------------
-- 图谱关系(全部绑定证据; 无证据关系拒绝入库)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `graph_relation` (
    `id`                     BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `knowledge_base_id`      BIGINT       NOT NULL COMMENT '所属知识库ID',
    `source_entity_id`       BIGINT       NOT NULL COMMENT '源实体ID',
    `target_entity_id`       BIGINT       NOT NULL COMMENT '目标实体ID',
    `relation_type`          VARCHAR(48)  NOT NULL COMMENT '关系: BELONGS_TO_CWE/AFFECTS_PRODUCT/DESCRIBED_BY/RELATED_ATTACK/MITIGATED_BY/EXTRACTED_FROM',
    `evidence_document_id`   BIGINT       NOT NULL COMMENT '证据文档ID',
    `evidence_chunk_index`   INT          NOT NULL DEFAULT 0 COMMENT '证据分块序号',
    `evidence_text`          TEXT         COMMENT '证据原文片段',
    `extraction_method`      VARCHAR(16)  NOT NULL DEFAULT 'rule' COMMENT '抽取方式: rule/llm/sample_import',
    `confidence`             DECIMAL(4,3) NOT NULL DEFAULT 0.800 COMMENT '置信度',
    `reviewed`               TINYINT      NOT NULL DEFAULT 0 COMMENT '是否人工审核: 0否 1是',
    `created_at`             DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`             DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`                TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除: 0否 1是',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_rel_evidence` (`source_entity_id`, `target_entity_id`, `relation_type`, `evidence_document_id`),
    KEY `idx_kb` (`knowledge_base_id`),
    KEY `idx_source` (`source_entity_id`),
    KEY `idx_target` (`target_entity_id`),
    KEY `idx_type` (`relation_type`)
) ENGINE = InnoDB COMMENT ='图谱关系表';

-- ---------------------------------------------------------------------
-- Wiki 编译任务(文档 → Wiki 页面/实体/关系 的异步流水线跟踪)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `wiki_compile_task` (
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `knowledge_base_id` BIGINT       NOT NULL COMMENT '知识库ID',
    `document_id`       BIGINT       NOT NULL COMMENT '文档ID',
    `status`            VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT '状态: PENDING/RUNNING/COMPLETED/FAILED',
    `pages_created`     INT          NOT NULL DEFAULT 0 COMMENT '新建页面数',
    `pages_updated`     INT          NOT NULL DEFAULT 0 COMMENT '更新页面数',
    `entities_created`  INT          NOT NULL DEFAULT 0 COMMENT '新建实体数',
    `relations_created` INT          NOT NULL DEFAULT 0 COMMENT '新建关系数',
    `conflicts`         JSON         DEFAULT NULL COMMENT '检测到的来源冲突列表',
    `result`            JSON         DEFAULT NULL COMMENT '编译结果摘要',
    `error_msg`         VARCHAR(1000) DEFAULT NULL COMMENT '失败原因',
    `started_at`        DATETIME     DEFAULT NULL COMMENT '开始时间',
    `finished_at`       DATETIME     DEFAULT NULL COMMENT '结束时间',
    `created_by`        BIGINT       DEFAULT NULL COMMENT '创建人',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`           TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除: 0否 1是',
    PRIMARY KEY (`id`),
    KEY `idx_document` (`document_id`),
    KEY `idx_status` (`status`)
) ENGINE = InnoDB COMMENT ='Wiki 编译任务表';

-- ---------------------------------------------------------------------
-- Agent 研究任务(可观察/可恢复的多阶段工作流)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `agent_task` (
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `task_uuid`         VARCHAR(36)  NOT NULL COMMENT '任务UUID(SSE 事件关联)',
    `user_id`           BIGINT       NOT NULL COMMENT '发起用户ID',
    `conversation_id`   BIGINT       DEFAULT NULL COMMENT '关联会话ID',
    `knowledge_base_id` BIGINT       DEFAULT NULL COMMENT '知识库ID',
    `question`          TEXT         NOT NULL COMMENT '研究问题',
    `mode`              VARCHAR(16)  NOT NULL DEFAULT 'agentic' COMMENT '模式: fast/agentic',
    `plan`              JSON         DEFAULT NULL COMMENT '研究计划(Planner 产出)',
    `status`            VARCHAR(20)  NOT NULL DEFAULT 'RUNNING' COMMENT '状态: RUNNING/COMPLETED/FAILED/CANCELLED',
    `nodes_executed`    JSON         DEFAULT NULL COMMENT '执行节点序列',
    `result`            JSON         DEFAULT NULL COMMENT '最终结果(答案/引用/指标)',
    `error_msg`         VARCHAR(1000) DEFAULT NULL COMMENT '失败原因',
    `total_ms`          INT          NOT NULL DEFAULT 0 COMMENT '总耗时(ms)',
    `cancel_requested`  TINYINT      NOT NULL DEFAULT 0 COMMENT '取消请求标记',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `updated_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`           TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除: 0否 1是',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_uuid` (`task_uuid`),
    KEY `idx_user` (`user_id`),
    KEY `idx_status` (`status`)
) ENGINE = InnoDB COMMENT ='Agent 研究任务表';

-- ---------------------------------------------------------------------
-- Agent 任务事件(执行轨迹持久化, 供时间线回放)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `agent_task_event` (
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `task_uuid`         VARCHAR(36)  NOT NULL COMMENT '任务UUID',
    `seq`               INT          NOT NULL COMMENT '事件序号',
    `node_name`         VARCHAR(48)  DEFAULT NULL COMMENT '节点名(planner/hybrid_retriever/...)',
    `event_type`        VARCHAR(32)  NOT NULL COMMENT '类型: task_start/node_start/node_done/node_error/citation_warning/task_done/task_failed/task_cancelled',
    `status`            VARCHAR(16)  DEFAULT NULL COMMENT '状态: running/done/error/skipped',
    `summary`           VARCHAR(600) DEFAULT NULL COMMENT '执行摘要',
    `data`              JSON         DEFAULT NULL COMMENT '节点输入输出摘要(脱敏)',
    `duration_ms`       INT          DEFAULT NULL COMMENT '节点耗时(ms)',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_task_seq` (`task_uuid`, `seq`)
) ENGINE = InnoDB COMMENT ='Agent 任务事件表';

-- ---------------------------------------------------------------------
-- 审计日志(关键操作结构化记录)
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `audit_log` (
    `id`                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`           BIGINT       DEFAULT NULL COMMENT '操作用户ID',
    `username`          VARCHAR(50)  DEFAULT NULL COMMENT '操作用户名',
    `action`            VARCHAR(48)  NOT NULL COMMENT '动作: login/login_failed/auth_denied/document_upload/document_delete/wiki_create/wiki_update/wiki_delete/wiki_review/wiki_compile/graph_import/graph_delete/agent_run/agent_cancel/eval_run/config_change/user_manage',
    `target_type`       VARCHAR(32)  DEFAULT NULL COMMENT '目标类型: kb/document/wiki_page/entity/relation/task/config/user',
    `target_id`         VARCHAR(64)  DEFAULT NULL COMMENT '目标标识',
    `detail`            JSON         DEFAULT NULL COMMENT '详情(不含敏感凭据)',
    `request_id`        VARCHAR(64)  DEFAULT NULL COMMENT '请求/任务关联ID',
    `ip`                VARCHAR(64)  DEFAULT NULL COMMENT '来源IP',
    `created_at`        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`),
    KEY `idx_action` (`action`),
    KEY `idx_created` (`created_at`)
) ENGINE = InnoDB COMMENT ='审计日志表';
