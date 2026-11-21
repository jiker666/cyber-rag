-- H2(MySQL 模式)测试库结构: 与 sql/init.sql 保持字段一致, 省略 MySQL 专有语法
CREATE TABLE IF NOT EXISTS `role` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `code` VARCHAR(50) NOT NULL,
    `name` VARCHAR(50) NOT NULL,
    `description` VARCHAR(255),
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `user` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `username` VARCHAR(50) NOT NULL,
    `password` VARCHAR(100) NOT NULL,
    `nickname` VARCHAR(50),
    `email` VARCHAR(100),
    `avatar` VARCHAR(255),
    `role_id` BIGINT NOT NULL DEFAULT 2,
    `status` TINYINT DEFAULT 1,
    `last_login_at` DATETIME,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `knowledge_base` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `name` VARCHAR(100) NOT NULL,
    `description` VARCHAR(500),
    `category` VARCHAR(50),
    `cover_color` VARCHAR(20) DEFAULT '#409EFF',
    `doc_count` INT DEFAULT 0,
    `chunk_count` INT DEFAULT 0,
    `status` TINYINT DEFAULT 1,
    `created_by` BIGINT,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `document` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `knowledge_base_id` BIGINT NOT NULL,
    `name` VARCHAR(255) NOT NULL,
    `file_type` VARCHAR(20),
    `file_size` BIGINT DEFAULT 0,
    `file_path` VARCHAR(500),
    `chunk_count` INT DEFAULT 0,
    `char_count` INT DEFAULT 0,
    `status` VARCHAR(20) DEFAULT 'PENDING',
    `error_msg` VARCHAR(1000),
    `created_by` BIGINT,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `conversation` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `user_id` BIGINT NOT NULL,
    `title` VARCHAR(255) DEFAULT '新对话',
    `knowledge_base_id` BIGINT,
    `message_count` INT DEFAULT 0,
    `last_message_at` DATETIME,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `message` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `conversation_id` BIGINT NOT NULL,
    `role` VARCHAR(10) NOT NULL,
    `content` TEXT,
    `sources` TEXT,
    `trace` TEXT,
    `retrieval_time` INT DEFAULT 0,
    `generation_time` INT DEFAULT 0,
    `total_tokens` INT DEFAULT 0,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `qa_record` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `user_id` BIGINT,
    `conversation_id` BIGINT,
    `knowledge_base_id` BIGINT,
    `question` TEXT,
    `answer` TEXT,
    `sources` TEXT,
    `trace` TEXT,
    `retrieval_time` INT DEFAULT 0,
    `generation_time` INT DEFAULT 0,
    `total_time` INT DEFAULT 0,
    `total_tokens` INT DEFAULT 0,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `feedback` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `user_id` BIGINT NOT NULL,
    `message_id` BIGINT,
    `qa_record_id` BIGINT,
    `rating` TINYINT DEFAULT 1,
    `comment` VARCHAR(500),
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `rag_config` (
    `id` BIGINT PRIMARY KEY,
    `chunk_size` INT DEFAULT 512,
    `chunk_overlap` INT DEFAULT 100,
    `top_k` INT DEFAULT 5,
    `temperature` DECIMAL(3,2) DEFAULT 0.30,
    `score_threshold` DECIMAL(4,3) DEFAULT 0.300,
    `enable_reranker` TINYINT DEFAULT 0,
    `rerank_top_n` INT DEFAULT 3,
    `retrieval_strategy` VARCHAR(16) DEFAULT 'vector',
    `history_window` INT DEFAULT 6,
    `adaptive_enabled` TINYINT DEFAULT 0,
    `wiki_enabled` TINYINT DEFAULT 0,
    `graph_enabled` TINYINT DEFAULT 0,
    `updated_by` BIGINT,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS `evaluation_dataset` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `name` VARCHAR(100) NOT NULL,
    `description` VARCHAR(500),
    `item_count` INT DEFAULT 0,
    `created_by` BIGINT,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `evaluation_item` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `dataset_id` BIGINT NOT NULL,
    `question` TEXT NOT NULL,
    `reference_answer` TEXT,
    `expected_keywords` VARCHAR(500),
    `expected_source` VARCHAR(255),
    `category` VARCHAR(50),
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `evaluation_task` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `name` VARCHAR(100) NOT NULL,
    `mode` VARCHAR(20) NOT NULL,
    `knowledge_base_id` BIGINT,
    `dataset_id` BIGINT NOT NULL,
    `top_k` INT,
    `chunk_size` INT,
    `chunk_overlap` INT,
    `temperature` DECIMAL(3,2),
    `enable_reranker` TINYINT DEFAULT 0,
    `retrieval_strategy` VARCHAR(16) DEFAULT 'vector',
    `adaptive_enabled` TINYINT DEFAULT NULL,
    `entity_boost` TINYINT DEFAULT NULL,
    `rerank_gating` TINYINT DEFAULT NULL,
    `dynamic_context` TINYINT DEFAULT NULL,
    `use_caches` TINYINT DEFAULT NULL,
    `wiki_enabled` TINYINT DEFAULT NULL,
    `graph_enabled` TINYINT DEFAULT NULL,
    `use_agent` TINYINT DEFAULT NULL,
    `total` INT DEFAULT 0,
    `completed` INT DEFAULT 0,
    `failed` INT DEFAULT 0,
    `status` VARCHAR(20) DEFAULT 'PENDING',
    `metrics` TEXT,
    `error_msg` VARCHAR(1000),
    `created_by` BIGINT,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `evaluation_result` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `task_id` BIGINT NOT NULL,
    `item_id` BIGINT NOT NULL,
    `question` TEXT NOT NULL,
    `mode` VARCHAR(20) NOT NULL,
    `answer` TEXT,
    `sources` TEXT,
    `trace` TEXT,
    `retrieval_time` INT DEFAULT 0,
    `generation_time` INT DEFAULT 0,
    `total_time` INT DEFAULT 0,
    `prompt_tokens` INT DEFAULT 0,
    `completion_tokens` INT DEFAULT 0,
    `error` VARCHAR(500),
    `retrieval_hit` TINYINT,
    `precision_at_k` DECIMAL(5,4),
    `recall_at_k` DECIMAL(5,4),
    `ndcg_at_k` DECIMAL(5,4),
    `mrr` DECIMAL(5,4),
    `keyword_hit_rate` DECIMAL(5,4),
    `citation_matched` TINYINT,
    `route` VARCHAR(20),
    `rerank_used` TINYINT,
    `context_tokens` INT,
    `manual_correctness` TINYINT DEFAULT 0,
    `manual_relevance` TINYINT DEFAULT 0,
    `manual_completeness` TINYINT DEFAULT 0,
    `manual_hallucination` TINYINT DEFAULT 0,
    `manual_scored` TINYINT DEFAULT 0,
    `manual_comment` VARCHAR(500),
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

-- =====================================================================
-- CYBERRAG X: Wiki / Graph / Agent / Audit(与 sql/init.sql 字段一致, JSON→TEXT)
-- =====================================================================

CREATE TABLE IF NOT EXISTS `wiki_page` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `knowledge_base_id` BIGINT NOT NULL,
    `title` VARCHAR(200) NOT NULL,
    `page_type` VARCHAR(32) DEFAULT 'concept',
    `summary` VARCHAR(600),
    `content_md` TEXT,
    `status` VARCHAR(20) DEFAULT 'DRAFT',
    `tags` TEXT,
    `entity_refs` TEXT,
    `linked_page_ids` TEXT,
    `version` INT DEFAULT 1,
    `compile_task_id` BIGINT,
    `generated_by` VARCHAR(16) DEFAULT 'llm',
    `source_count` INT DEFAULT 0,
    `created_by` BIGINT,
    `reviewed_by` BIGINT,
    `reviewed_at` DATETIME,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS `uk_wiki_kb_title` ON `wiki_page` (`knowledge_base_id`, `title`);

CREATE TABLE IF NOT EXISTS `wiki_page_version` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `page_id` BIGINT NOT NULL,
    `version` INT NOT NULL,
    `title` VARCHAR(200) NOT NULL,
    `summary` VARCHAR(600),
    `content_md` TEXT,
    `change_summary` VARCHAR(600),
    `sources_snapshot` TEXT,
    `created_by` BIGINT,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS `wiki_source_ref` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `page_id` BIGINT NOT NULL,
    `version_id` BIGINT,
    `document_id` BIGINT NOT NULL,
    `chunk_index` INT DEFAULT 0,
    `page_no` INT,
    `evidence_text` TEXT,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS `graph_entity` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `knowledge_base_id` BIGINT NOT NULL,
    `entity_type` VARCHAR(32) NOT NULL,
    `name` VARCHAR(255) NOT NULL,
    `normalized_name` VARCHAR(255) NOT NULL,
    `description` VARCHAR(600),
    `aliases` TEXT,
    `mention_count` INT DEFAULT 1,
    `avg_confidence` DECIMAL(4,3) DEFAULT 0.800,
    `review_status` VARCHAR(16) DEFAULT 'PENDING',
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `graph_relation` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `knowledge_base_id` BIGINT NOT NULL,
    `source_entity_id` BIGINT NOT NULL,
    `target_entity_id` BIGINT NOT NULL,
    `relation_type` VARCHAR(48) NOT NULL,
    `evidence_document_id` BIGINT NOT NULL,
    `evidence_chunk_index` INT DEFAULT 0,
    `evidence_text` TEXT,
    `extraction_method` VARCHAR(16) DEFAULT 'rule',
    `confidence` DECIMAL(4,3) DEFAULT 0.800,
    `reviewed` TINYINT DEFAULT 0,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `wiki_compile_task` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `knowledge_base_id` BIGINT NOT NULL,
    `document_id` BIGINT NOT NULL,
    `status` VARCHAR(20) DEFAULT 'PENDING',
    `pages_created` INT DEFAULT 0,
    `pages_updated` INT DEFAULT 0,
    `entities_created` INT DEFAULT 0,
    `relations_created` INT DEFAULT 0,
    `conflicts` TEXT,
    `result` TEXT,
    `error_msg` VARCHAR(1000),
    `started_at` DATETIME,
    `finished_at` DATETIME,
    `created_by` BIGINT,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);

CREATE TABLE IF NOT EXISTS `agent_task` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `task_uuid` VARCHAR(36) NOT NULL,
    `user_id` BIGINT NOT NULL,
    `conversation_id` BIGINT,
    `knowledge_base_id` BIGINT,
    `question` TEXT NOT NULL,
    `mode` VARCHAR(16) DEFAULT 'agentic',
    `plan` TEXT,
    `status` VARCHAR(20) DEFAULT 'RUNNING',
    `nodes_executed` TEXT,
    `result` TEXT,
    `error_msg` VARCHAR(1000),
    `total_ms` INT DEFAULT 0,
    `cancel_requested` TINYINT DEFAULT 0,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME DEFAULT CURRENT_TIMESTAMP,
    `deleted` TINYINT DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS `uk_agent_uuid` ON `agent_task` (`task_uuid`);

CREATE TABLE IF NOT EXISTS `agent_task_event` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `task_uuid` VARCHAR(36) NOT NULL,
    `seq` INT NOT NULL,
    `node_name` VARCHAR(48),
    `event_type` VARCHAR(32) NOT NULL,
    `status` VARCHAR(16),
    `summary` VARCHAR(600),
    `data` TEXT,
    `duration_ms` INT,
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS `audit_log` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `user_id` BIGINT,
    `username` VARCHAR(50),
    `action` VARCHAR(48) NOT NULL,
    `target_type` VARCHAR(32),
    `target_id` VARCHAR(64),
    `detail` TEXT,
    `request_id` VARCHAR(64),
    `ip` VARCHAR(64),
    `created_at` DATETIME DEFAULT CURRENT_TIMESTAMP
);
