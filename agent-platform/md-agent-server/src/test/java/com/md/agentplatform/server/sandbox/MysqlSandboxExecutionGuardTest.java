package com.md.agentplatform.server.sandbox;

import com.md.agentplatform.server.config.SandboxProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.sandbox.SandboxIsolationKey;
import io.agentscope.harness.agent.sandbox.SandboxLease;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class MysqlSandboxExecutionGuardTest {

    private MysqlSandboxExecutionGuard guard;

    @AfterEach
    void tearDown() {
        if (guard != null) {
            guard.close();
        }
    }

    @Test
    void sameAgentSessionWaitsUntilLeaseReleased() throws Exception {
        SandboxProperties.MysqlLock properties = new SandboxProperties.MysqlLock();
        properties.setTableName("sandbox_lock_test");
        properties.setLeaseDuration(Duration.ofSeconds(1));
        properties.setRetryInterval(Duration.ofMillis(30));

        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:md_admin_lock;MODE=MySQL;DB_CLOSE_DELAY=-1");
        guard = new MysqlSandboxExecutionGuard(dataSource, properties);
        SandboxIsolationKey key = key("session-1");

        SandboxLease first = guard.scopedToAgent("agent-a").tryEnter(key);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<SandboxLease> second =
                    executor.submit(() -> guard.scopedToAgent("agent-a").tryEnter(key));
            Thread.sleep(150);
            assertThat(second.isDone()).isFalse();
            first.close();
            SandboxLease acquired = second.get(3, TimeUnit.SECONDS);
            acquired.close();
        } finally {
            first.close();
            executor.shutdownNow();
        }
    }

    @Test
    void differentAgentsDoNotBlockEachOther() throws Exception {
        SandboxProperties.MysqlLock properties = new SandboxProperties.MysqlLock();
        properties.setTableName("sandbox_lock_agent_test");

        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:md_admin_lock_agent;MODE=MySQL;DB_CLOSE_DELAY=-1");
        guard = new MysqlSandboxExecutionGuard(dataSource, properties);
        SandboxIsolationKey key = key("shared-session");

        SandboxLease first = guard.scopedToAgent("agent-a").tryEnter(key);
        SandboxLease second = guard.scopedToAgent("agent-b").tryEnter(key);
        first.close();
        second.close();
    }

    private static SandboxIsolationKey key(String sessionId) {
        return SandboxIsolationKey.resolve(
                IsolationScope.SESSION,
                RuntimeContext.builder().sessionId(sessionId).build(),
                "agent").orElseThrow();
    }
}
