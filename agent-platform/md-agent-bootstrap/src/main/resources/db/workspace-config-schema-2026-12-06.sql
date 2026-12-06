-- 可维护工作区配置：TOS 保存文件正文，本库保存 revision、当前指针和版本审计。
CREATE TABLE IF NOT EXISTS `md_workspace_config_catalog`
(
    `agent_name`    VARCHAR(128) NOT NULL,
    `scope_type`    VARCHAR(16)  NOT NULL COMMENT 'AGENT | USER',
    `scope_id`      VARCHAR(128) NOT NULL COMMENT 'AGENT 时为 agent_name；USER 时为 userId',
    `revision`      BIGINT       NOT NULL DEFAULT 0,
    `updated_at_ms` BIGINT       NOT NULL DEFAULT 0,
    PRIMARY KEY (`agent_name`, `scope_type`, `scope_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='工作区配置 revision 目录';

CREATE TABLE IF NOT EXISTS `md_workspace_config_file`
(
    `agent_name`     VARCHAR(128) NOT NULL,
    `scope_type`     VARCHAR(16)  NOT NULL,
    `scope_id`       VARCHAR(128) NOT NULL,
    `logical_path`   VARCHAR(384) NOT NULL,
    `object_key`     VARCHAR(1024)         DEFAULT NULL,
    `revision`       BIGINT       NOT NULL,
    `entity_version` BIGINT       NOT NULL DEFAULT 0,
    `etag`           VARCHAR(255)          DEFAULT NULL,
    `sha256`         CHAR(64)              DEFAULT NULL,
    `size_bytes`     BIGINT       NOT NULL DEFAULT 0,
    `content_type`   VARCHAR(128)          DEFAULT NULL,
    `deleted`        TINYINT(1)   NOT NULL DEFAULT 0,
    `created_by`     VARCHAR(128)          DEFAULT NULL,
    `updated_by`     VARCHAR(128)          DEFAULT NULL,
    `created_at_ms`  BIGINT       NOT NULL,
    `updated_at_ms`  BIGINT       NOT NULL,
    PRIMARY KEY (`agent_name`, `scope_type`, `scope_id`, `logical_path`),
    KEY `idx_workspace_config_updated` (`agent_name`, `updated_at_ms`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='工作区配置当前指针；object_key 指向 TOS 不可变对象';

CREATE TABLE IF NOT EXISTS `md_workspace_config_version`
(
    `version_id`     VARCHAR(64)   NOT NULL,
    `agent_name`     VARCHAR(128)  NOT NULL,
    `scope_type`     VARCHAR(16)   NOT NULL,
    `scope_id`       VARCHAR(128)  NOT NULL,
    `logical_path`   VARCHAR(384)  NOT NULL,
    `revision`       BIGINT        NOT NULL,
    `entity_version` BIGINT        NOT NULL,
    `action`         VARCHAR(16)   NOT NULL COMMENT 'CREATE | UPDATE | DELETE | RESTORE',
    `object_key`     VARCHAR(1024)          DEFAULT NULL,
    `etag`           VARCHAR(255)           DEFAULT NULL,
    `sha256`         CHAR(64)               DEFAULT NULL,
    `size_bytes`     BIGINT        NOT NULL DEFAULT 0,
    `change_note`    VARCHAR(512)           DEFAULT NULL,
    `created_by`     VARCHAR(128)           DEFAULT NULL,
    `created_at_ms`  BIGINT        NOT NULL,
    PRIMARY KEY (`version_id`),
    KEY `idx_workspace_config_version_path`
        (`agent_name`, `scope_type`, `scope_id`, `logical_path`, `revision`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='工作区配置版本与操作审计';
