package com.md.agentplatform.server.sandbox;

import com.md.agentplatform.server.config.SandboxProperties;
import io.agentscope.harness.agent.sandbox.SandboxExecutionGuard;
import io.agentscope.harness.agent.sandbox.SandboxIsolationKey;
import io.agentscope.harness.agent.sandbox.SandboxLease;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * MySQL 跨 Pod 沙箱执行锁，带租约自动续期。
 */
public final class MysqlSandboxExecutionGuard implements SandboxExecutionGuard {

    private static final Logger log = LoggerFactory.getLogger(MysqlSandboxExecutionGuard.class);
    private static final Pattern TABLE_NAME = Pattern.compile("[A-Za-z0-9_]{1,64}");
    private static final int MAX_LOCK_KEY_LENGTH = 191;

    private final DataSource dataSource;
    private final String tableName;
    private final long leaseMillis;
    private final long retryMillis;
    private final ScheduledExecutorService renewer;

    public MysqlSandboxExecutionGuard(DataSource dataSource, SandboxProperties.MysqlLock properties) {
        this.dataSource = dataSource;
        this.tableName = validateTable(properties.getTableName());
        this.leaseMillis = Math.max(1_000L, properties.getLeaseDuration().toMillis());
        this.retryMillis = Math.max(20L, properties.getRetryInterval().toMillis());
        this.renewer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "sandbox-mysql-lock-renewer");
            thread.setDaemon(true);
            return thread;
        });
        initializeSchema();
        renewer.scheduleAtFixedRate(this::cleanupExpired, 1, 60, TimeUnit.SECONDS);
    }

    @Override
    public SandboxLease tryEnter(SandboxIsolationKey key) throws InterruptedException {
        return acquire(lockKey(null, key));
    }

    public SandboxExecutionGuard scopedToAgent(String agentId) {
        String scope = agentId == null ? "" : agentId.trim();
        return key -> acquire(lockKey(scope, key));
    }

    @PreDestroy
    public void close() {
        renewer.shutdownNow();
    }

    private SandboxLease acquire(String lockKey) throws InterruptedException {
        String ownerToken = UUID.randomUUID().toString().replace("-", "");
        while (!tryAcquire(lockKey, ownerToken)) {
            Thread.sleep(retryMillis);
        }
        return new Lease(lockKey, ownerToken);
    }

    private boolean tryAcquire(String lockKey, String ownerToken) {
        long now = System.currentTimeMillis();
        long expiresAt = now + leaseMillis;
        try (Connection connection = dataSource.getConnection()) {
            int reclaimed;
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE `" + tableName + "` SET owner_token=?, lease_expires_at=?, "
                            + "updated_at=CURRENT_TIMESTAMP(6) WHERE lock_key=? AND lease_expires_at<=?")) {
                update.setString(1, ownerToken);
                update.setLong(2, expiresAt);
                update.setString(3, lockKey);
                update.setLong(4, now);
                reclaimed = update.executeUpdate();
            }
            if (reclaimed == 0) {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT IGNORE INTO `" + tableName + "` "
                                + "(lock_key,owner_token,lease_expires_at,created_at,updated_at) "
                                + "VALUES(?,?,?,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6))")) {
                    insert.setString(1, lockKey);
                    insert.setString(2, ownerToken);
                    insert.setLong(3, expiresAt);
                    insert.executeUpdate();
                }
            }
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT owner_token,lease_expires_at FROM `" + tableName + "` WHERE lock_key=?")) {
                select.setString(1, lockKey);
                try (ResultSet result = select.executeQuery()) {
                    return result.next()
                            && ownerToken.equals(result.getString(1))
                            && result.getLong(2) > System.currentTimeMillis();
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to acquire MySQL sandbox lock: " + lockKey, e);
        }
    }

    private boolean renew(String lockKey, String ownerToken) {
        long expiresAt = System.currentTimeMillis() + leaseMillis;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement update = connection.prepareStatement(
                     "UPDATE `" + tableName + "` SET lease_expires_at=?, "
                             + "updated_at=CURRENT_TIMESTAMP(6) WHERE lock_key=? AND owner_token=?")) {
            update.setLong(1, expiresAt);
            update.setString(2, lockKey);
            update.setString(3, ownerToken);
            return update.executeUpdate() == 1;
        } catch (SQLException e) {
            log.warn("[sandbox-lock] renew failed key={}: {}", lockKey, e.getMessage());
            return false;
        }
    }

    private void release(String lockKey, String ownerToken) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement delete = connection.prepareStatement(
                     "DELETE FROM `" + tableName + "` WHERE lock_key=? AND owner_token=?")) {
            delete.setString(1, lockKey);
            delete.setString(2, ownerToken);
            delete.executeUpdate();
        } catch (SQLException e) {
            log.warn("[sandbox-lock] release failed key={}: {}", lockKey, e.getMessage());
        }
    }

    private void cleanupExpired() {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement delete = connection.prepareStatement(
                     "DELETE FROM `" + tableName + "` WHERE lease_expires_at<?")) {
            delete.setLong(1, System.currentTimeMillis());
            delete.executeUpdate();
        } catch (SQLException e) {
            log.warn("[sandbox-lock] expired cleanup failed: {}", e.getMessage());
        }
    }

    private void initializeSchema() {
        String ddl = "CREATE TABLE IF NOT EXISTS `" + tableName + "` ("
                + "lock_key VARCHAR(191) NOT NULL,owner_token VARCHAR(64) NOT NULL,"
                + "lease_expires_at BIGINT NOT NULL,"
                + "created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),"
                + "updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) "
                + "ON UPDATE CURRENT_TIMESTAMP(6),PRIMARY KEY(lock_key),"
                + "KEY idx_sandbox_lock_expiry(lease_expires_at)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci";
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(ddl);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to initialize sandbox lock table: " + tableName, e);
        }
    }

    private String lockKey(String agentId, SandboxIsolationKey key) {
        String raw = (agentId == null || agentId.isBlank() ? "" : agentId + ":")
                + key.getScope().name() + ":" + key.getValue();
        return raw.length() <= MAX_LOCK_KEY_LENGTH ? raw : "sha256:" + sha256(raw);
    }

    private static String validateTable(String table) {
        String value = table == null ? "" : table.trim();
        if (!TABLE_NAME.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid sandbox lock table: " + table);
        }
        return value;
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot hash lock key", e);
        }
    }

    private final class Lease implements SandboxLease {
        private final String lockKey;
        private final String ownerToken;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final ScheduledFuture<?> renewal;

        private Lease(String lockKey, String ownerToken) {
            this.lockKey = lockKey;
            this.ownerToken = ownerToken;
            long period = Math.max(100L, leaseMillis / 3);
            this.renewal = renewer.scheduleAtFixedRate(
                    this::renewSafely, period, period, TimeUnit.MILLISECONDS);
        }

        private void renewSafely() {
            if (!closed.get() && !renew(lockKey, ownerToken)) {
                renewal.cancel(false);
            }
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            renewal.cancel(false);
            release(lockKey, ownerToken);
        }
    }
}
