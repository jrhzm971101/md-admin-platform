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
