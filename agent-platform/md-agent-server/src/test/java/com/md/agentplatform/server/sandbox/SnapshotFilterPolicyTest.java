package com.md.agentplatform.server.sandbox;

import com.md.agentplatform.server.config.SandboxProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

/** Nacos 刷新 Environment 后，下一次 current() 必须立即读到新规则，不依赖重启。 */
class SnapshotFilterPolicyTest {

    @Test
    void currentPolicyReadsLatestEnvironmentWithoutRestart() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("agent-platform.sandbox.snapshot.allowed-paths[0]", "code/")
                .withProperty("agent-platform.sandbox.snapshot.exclude-paths[0]", ".git/")
                .withProperty("agent-platform.sandbox.snapshot.max-hydrate-bytes", "1024");
        SnapshotFilterPolicy policy = new SnapshotFilterPolicy(environment, new SandboxProperties());

        SnapshotFilterPolicy.Policy first = policy.current();
        assertThat(first.allowedPaths()).containsExactly("code/");
        assertThat(first.excludePaths()).containsExactly(".git/");
        assertThat(first.maxHydrateBytes()).isEqualTo(1024L);

        environment.setProperty("agent-platform.sandbox.snapshot.allowed-paths[0]", "memory/");
        environment.setProperty("agent-platform.sandbox.snapshot.allowed-paths[1]", "skills/");
        environment.setProperty("agent-platform.sandbox.snapshot.max-hydrate-bytes", "2048");

        SnapshotFilterPolicy.Policy updated = policy.current();
        assertThat(updated.allowedPaths()).containsExactly("memory/", "skills/");
        assertThat(updated.maxHydrateBytes()).isEqualTo(2048L);
    }

    @Test
    void missingEnvironmentKeysFallBackToSafeDefaults() {
        SnapshotFilterPolicy policy = new SnapshotFilterPolicy(
                new MockEnvironment(), new SandboxProperties());

        SnapshotFilterPolicy.Policy current = policy.current();
        assertThat(current.allowedPaths()).contains("code/", "skills/", "MEMORY.md");
        assertThat(current.excludePaths()).contains(".git/", "node_modules/", "target/");
        assertThat(current.maxHydrateBytes()).isGreaterThan(0L);
    }
}
