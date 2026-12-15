package com.md.agentplatform.server.artifact;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArtifactRepositoryTest {

    private ArtifactRepository repository;
    private TransactionTemplate transaction;

    @BeforeEach
    void setUp() {
        String name = "artifact-" + UUID.randomUUID().toString().replace("-", "");
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + name
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        schema(jdbc);
        repository = new ArtifactRepository(jdbc);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @Test
    void reservationReadyQueryQuotaAndTurnBindingWorkTogether() {
        ArtifactRepository.ReservationRequest request = request("art-1", "turn-1", "op-1", 100);
        ArtifactRecord uploading = transaction.execute(status -> repository.reserve(request));
        assertNotNull(uploading);
        assertEquals(ArtifactService.STATUS_UPLOADING, uploading.status());

        ArtifactRecord ready = transaction.execute(status ->
                repository.markReady("art-1", "v1", 1000, Long.MAX_VALUE));
        assertEquals(ArtifactService.STATUS_READY, ready.status());
        assertEquals(1, repository.findReadyByRun("run-1").size());

        ArtifactRecord claimed = transaction.execute(status ->
                repository.claimDeletion("art-1", 2000));
        assertEquals(ArtifactService.STATUS_DELETING, claimed.status());
        repository.markDeleted("art-1", 3000);
        assertEquals(ArtifactService.STATUS_DELETED,
                repository.findByArtifactId("art-1").status());

        repository.bindMessage("turn-1", "run-1", "msg-1", "ASSISTANT");
        assertEquals("turn-1", repository.findTurnIds(List.of("msg-1")).get("msg-1"));
    }

    @Test
    void sameOperationKeyReturnsExistingArtifactInsteadOfDoubleChargingQuota() {
        ArtifactRepository.ReservationRequest request = request("art-1", "turn-1", "op-1", 100);
        transaction.execute(status -> repository.reserve(request));

        ArtifactRepository.ReservationRequest duplicate = request(
                "art-new", "turn-1", "op-1", 100);
        ArtifactRecord existing = transaction.execute(status -> repository.reserve(duplicate));

        assertEquals("art-1", existing.artifactId());
        assertTrue(existing.readyAtMs() == null);
    }

    @Test
    void quotaIsSerializedAndRejectsAnotherArtifactOverLimit() {
        ArtifactRepository.ReservationRequest request = request("art-1", "turn-1", "op-1", 100);
        transaction.execute(status -> repository.reserve(request));

        ArtifactRepository.ReservationRequest tooLarge = request(
                "art-2", "turn-1", "op-2", 101);
        ArtifactException error = assertThrows(
                ArtifactException.class,
                () -> transaction.execute(status -> repository.reserve(tooLarge)));
        assertEquals(ArtifactException.Kind.QUOTA, error.kind());
    }

    private static ArtifactRepository.ReservationRequest request(
            String artifactId,
            String turnId,
            String operationKey,
            long size) {
        return new ArtifactRepository.ReservationRequest(
                artifactId,
                turnId,
                "run-1",
                "demo",
                "demo",
                "alice",
                "session-1",
                artifactId + ".txt",
                "text/plain; charset=utf-8",
                size,
                "a".repeat(64),
                "bucket",
                "prefix/" + artifactId,
                operationKey,
                100,
                200,
                10,
                50,
                200);
    }

    private static void schema(JdbcTemplate jdbc) {
        jdbc.execute("""
                CREATE TABLE md_chat_artifact_quota (
                  owner_id VARCHAR(255) PRIMARY KEY,
                  reserved_bytes BIGINT NOT NULL,
                  updated_at_ms BIGINT NOT NULL
                )
                """);
        jdbc.execute("""
                CREATE TABLE md_chat_artifact (
                  artifact_id VARCHAR(64) PRIMARY KEY,
                  turn_id VARCHAR(160) NOT NULL,
                  run_id VARCHAR(128) NOT NULL,
                  root_agent_name VARCHAR(255) NOT NULL,
                  producer_agent_name VARCHAR(255) NOT NULL,
                  owner_id VARCHAR(255) NOT NULL,
                  session_id VARCHAR(255) NOT NULL,
                  file_name VARCHAR(255) NOT NULL,
                  mime_type VARCHAR(128) NOT NULL,
                  size_bytes BIGINT NOT NULL,
                  sha256 VARCHAR(64) NOT NULL,
                  storage_bucket VARCHAR(128) NOT NULL,
                  storage_key VARCHAR(512) NOT NULL,
                  object_version_id VARCHAR(256),
                  status VARCHAR(16) NOT NULL,
                  operation_key VARCHAR(64) NOT NULL UNIQUE,
                  failure_code VARCHAR(64),
                  created_at_ms BIGINT NOT NULL,
                  ready_at_ms BIGINT,
                  expires_at_ms BIGINT,
                  deleted_at_ms BIGINT
                )
                """);
        jdbc.execute("""
                CREATE TABLE md_chat_turn_message (
                  turn_id VARCHAR(160) NOT NULL,
                  message_id VARCHAR(160) NOT NULL PRIMARY KEY,
                  run_id VARCHAR(128) NOT NULL,
                  message_role VARCHAR(16) NOT NULL,
                  created_at_ms BIGINT NOT NULL
                )
                """);
    }
}
