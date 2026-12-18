-- RAG 模块 Wiki 增量同步状态。
-- Elasticsearch 索引 mapping 见 md-agent-server/src/main/resources/es/doc-vector-mapping.json。

CREATE TABLE IF NOT EXISTS `md_rag_wiki_sync_state` (
    `id`             TINYINT       NOT NULL DEFAULT 1,
    `last_sync_time` DATETIME(3)   NOT NULL,
    `last_status`    VARCHAR(32)   NOT NULL DEFAULT 'SUCCESS',
    `last_message`   VARCHAR(1024) DEFAULT NULL,
    `updated_at`     DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                                  ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='RAG Wiki 增量同步状态';

-- 每次标准问答或智能体问答的不可变评测样本。
CREATE TABLE IF NOT EXISTS `md_rag_answer_record` (
    `id`                      BIGINT        NOT NULL AUTO_INCREMENT,
    `query_id`                VARCHAR(64)   NOT NULL,
    `user_id`                 VARCHAR(128)  NOT NULL,
    `mode`                    VARCHAR(16)   NOT NULL,
    `prompt_version`          VARCHAR(64)   NOT NULL,
    `query_text`              TEXT          NOT NULL,
    `answer`                  LONGTEXT      NOT NULL,
    `model_ref`               VARCHAR(128)  DEFAULT NULL,
    `model_name`              VARCHAR(255)  DEFAULT NULL,
    `provider`                VARCHAR(64)   DEFAULT NULL,
    `agent_id`                VARCHAR(255)  DEFAULT NULL,
    `session_id`              VARCHAR(255)  DEFAULT NULL,
    `run_id`                  VARCHAR(128)  DEFAULT NULL,
    `sources_json`            LONGTEXT      NOT NULL,
    `source_count`            INT           NOT NULL DEFAULT 0,
    `retrieval_elapsed_ms`    BIGINT        NOT NULL DEFAULT 0,
    `generation_elapsed_ms`   BIGINT        NOT NULL DEFAULT 0,
    `elapsed_ms`              BIGINT        NOT NULL DEFAULT 0,
    `input_tokens`            INT           NOT NULL DEFAULT 0,
    `output_tokens`           INT           NOT NULL DEFAULT 0,
    `created_at_ms`           BIGINT        NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_rag_answer_query_id` (`query_id`),
    KEY `idx_rag_answer_user_time` (`user_id`, `created_at_ms`),
    KEY `idx_rag_answer_mode_model` (`mode`, `model_ref`, `created_at_ms`),
    KEY `idx_rag_answer_agent` (`agent_id`, `created_at_ms`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='RAG 问答题评测记录';

-- 文档异步入库任务。source_kind=LOCAL/TOS 表示上传暂存，LOCATION 表示 URL/路径导入。
CREATE TABLE IF NOT EXISTS `md_rag_ingestion_task` (
    `task_id`           VARCHAR(64)   NOT NULL,
    `document_id`       VARCHAR(128)  DEFAULT NULL,
    `parent_doc_id`     VARCHAR(128)  NOT NULL,
    `source_name`       VARCHAR(512)  NOT NULL,
    `source_kind`       VARCHAR(16)   NOT NULL,
    `source_ref`        VARCHAR(2048) NOT NULL,
    `original_location` VARCHAR(2048) NOT NULL,
    `media_type`        VARCHAR(128)  DEFAULT NULL,
    `owner_user_id`     VARCHAR(128)  NOT NULL,
    `owner_name`        VARCHAR(255)  DEFAULT NULL,
    `status`            VARCHAR(32)   NOT NULL,
    `message`           VARCHAR(1024) DEFAULT NULL,
    `chunks_indexed`    INT           NOT NULL DEFAULT 0,
    `error_message`     VARCHAR(2048) DEFAULT NULL,
    `worker_id`         VARCHAR(128)  DEFAULT NULL,
    `created_at_ms`     BIGINT        NOT NULL,
    `started_at_ms`     BIGINT        DEFAULT NULL,
    `updated_at_ms`     BIGINT        NOT NULL,
    `finished_at_ms`    BIGINT        DEFAULT NULL,
    PRIMARY KEY (`task_id`),
    KEY `idx_rag_ingestion_owner_time` (`owner_user_id`, `created_at_ms`),
    KEY `idx_rag_ingestion_status_time` (`status`, `created_at_ms`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='RAG 文档异步入库任务';
