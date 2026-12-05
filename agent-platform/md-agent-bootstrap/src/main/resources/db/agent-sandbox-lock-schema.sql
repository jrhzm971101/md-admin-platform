CREATE TABLE IF NOT EXISTS `agent_sandbox_execution_lock` (
  `lock_key` VARCHAR(191) NOT NULL,
  `owner_token` VARCHAR(64) NOT NULL,
  `lease_expires_at` BIGINT NOT NULL,
  `created_at` TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  `updated_at` TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
    ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`lock_key`),
  KEY `idx_sandbox_lock_expiry` (`lease_expires_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
