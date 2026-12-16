package com.md.agentplatform.server.sandbox;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SandboxIdleCleanupJobTest {

    @Test
    void lastUsedAtPrefersAnnotation() {
        var meta = new ObjectMetaBuilder()
                .withName("as-sbx-test")
                .withCreationTimestamp("2026-12-16T00:00:00Z")
                .withAnnotations(Map.of(
                        SessionReusableKubernetesSandboxClient.LAST_USED_ANNOTATION,
                        "1797400000000"))
                .build();

        assertThat(SandboxIdleCleanupJob.lastUsedAtMs(meta)).isEqualTo(1797400000000L);
    }

    @Test
    void lastUsedAtFallsBackToCreationTimestampForLegacyClaims() {
        var meta = new ObjectMetaBuilder()
                .withName("as-sbx-legacy")
                .withCreationTimestamp("2026-12-16T00:00:00Z")
                .build();

        assertThat(SandboxIdleCleanupJob.lastUsedAtMs(meta))
                .isEqualTo(Instant.parse("2026-12-16T00:00:00Z").toEpochMilli());
    }
}
