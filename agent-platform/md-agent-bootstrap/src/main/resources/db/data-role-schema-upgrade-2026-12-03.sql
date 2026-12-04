-- Agent 本地数据角色：角色与资源访问关系。

CREATE TABLE IF NOT EXISTS `md_role`
(
    `role_key`      VARCHAR(128) NOT NULL,
    `display_name`  VARCHAR(255) NOT NULL,
    `description`   VARCHAR(1024)         DEFAULT NULL,
    `enabled`       TINYINT(1)   NOT NULL DEFAULT 1,
    `created_at_ms` BIGINT       NOT NULL,
    `updated_at_ms` BIGINT       NOT NULL,
    `created_by`    VARCHAR(64)           DEFAULT NULL,
    `updated_by`    VARCHAR(64)           DEFAULT NULL,
    PRIMARY KEY (`role_key`),
    KEY `idx_role_enabled` (`enabled`),
    KEY `idx_role_updated` (`updated_at_ms`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='Agent 数据角色';

CREATE TABLE IF NOT EXISTS `md_role_permission`
(
    `role_key`     VARCHAR(128) NOT NULL,
    `resource_type` VARCHAR(16)  NOT NULL COMMENT 'AGENT / PROMPT / TOOL',
    `resource_key`  VARCHAR(128) NOT NULL,
    PRIMARY KEY (`role_key`, `resource_type`, `resource_key`),
    KEY `idx_role_resource` (`resource_type`, `resource_key`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='Agent 数据角色与资源访问关系';

CREATE TABLE IF NOT EXISTS `md_role_user`
(
    `role_key`      VARCHAR(128) NOT NULL,
    `user_id`       BIGINT       NOT NULL,
    `created_at_ms` BIGINT       NOT NULL,
    `created_by`    VARCHAR(64)  DEFAULT NULL,
    PRIMARY KEY (`role_key`, `user_id`),
    KEY `idx_role_user_user` (`user_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='Agent 数据角色与用户绑定';
