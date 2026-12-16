package com.md.agentplatform.server.artifact;

import com.md.agentplatform.model.chat.response.ChatArtifactView;
import com.md.agentplatform.server.config.ArtifactProperties;
import com.md.agentplatform.server.config.SandboxProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ArtifactServiceTest {

    private ArtifactRepository repository;
    private ArtifactObjectStore objects;
    private ArtifactProperties properties;
    private SandboxProperties sandbox;
    private ArtifactService service;

    @BeforeEach
    void setUp() {
        repository = mock(ArtifactRepository.class);
        objects = mock(ArtifactObjectStore.class);
        properties = new ArtifactProperties();
        properties.setRetention(Duration.ofDays(30));
        sandbox = new SandboxProperties();
        sandbox.getSnapshot().getTos().setBucket("test-bucket");
        service = new ArtifactService(repository, objects, properties, sandbox);
    }

    @Test
    void onlyPublishesAfterTosUploadAndDatabaseReady() {
        ArtifactToolContext context = context();
        when(repository.reserve(any())).thenAnswer(invocation -> {
            ArtifactRepository.ReservationRequest request = invocation.getArgument(0);
            return record(request, ArtifactService.STATUS_UPLOADING);
        });
        when(objects.put(anyString(), any(byte[].class), anyString(), anyString(), anyString()))
                .thenReturn(new ArtifactObjectStore.StoredObject("version-1", "etag-1"));
        when(objects.presignedDownloadUrl(anyString(), anyLong()))
                .thenReturn("https://tos.example/signed-download");
        when(repository.markReady(anyString(), anyString(), anyLong(), anyLong()))
                .thenAnswer(invocation -> {
                    ArtifactRecord uploading = captureReservation();
                    return new ArtifactRecord(
                            uploading.artifactId(), uploading.turnId(), uploading.runId(),
                            uploading.rootAgentName(), uploading.producerAgentName(),
                            uploading.ownerId(), uploading.sessionId(), uploading.fileName(),
                            uploading.mimeType(), uploading.sizeBytes(), uploading.sha256(),
                            uploading.storageBucket(), uploading.storageKey(), "version-1",
                            ArtifactService.STATUS_READY, uploading.operationKey(),
                            uploading.createdAtMs(), 100L, Long.MAX_VALUE, null);
                });

        ChatArtifactView view = service.createExport(
                context,
                "artifact-export-text",
                "报告.md",
                ".txt",
                "text/plain; charset=utf-8",
                "hello".getBytes(StandardCharsets.UTF_8));

        assertEquals("报告.txt", view.fileName());
        assertEquals("READY", view.status());
        assertEquals("https://tos.example/signed-download", view.downloadUrl());
        verify(objects).put(anyString(), any(byte[].class), anyString(), anyString(), anyString());
    }

    @Test
    void uploadFailureIsNeverDownloadableAndReleasesReservation() {
        when(repository.reserve(any())).thenAnswer(invocation -> {
            ArtifactRepository.ReservationRequest request = invocation.getArgument(0);
            return record(request, ArtifactService.STATUS_UPLOADING);
        });
        when(objects.put(anyString(), any(byte[].class), anyString(), anyString(), anyString()))
                .thenThrow(new ArtifactException(
                        ArtifactException.Kind.UNAVAILABLE, "文件保存服务暂时不可用"));

        assertThrows(ArtifactException.class, () -> service.createExport(
                context(),
                "artifact-export-text",
                "失败.txt",
                ".txt",
                "text/plain; charset=utf-8",
                "x".getBytes(StandardCharsets.UTF_8)));

        verify(repository).markFailed(anyString(), anyString());
        verify(repository, never()).markReady(anyString(), anyString(), anyLong(), anyLong());
    }

    @Test
    void differentOwnerCannotDownloadKnownArtifactId() {
        ArtifactRecord ready = new ArtifactRecord(
                "art-1", "turn-1", "run-1", "demo", "demo", "alice", "s1",
                "a.txt", "text/plain; charset=utf-8", 1, "sha", "bucket", "key", "v",
                ArtifactService.STATUS_READY, "op", 1L, 2L, Long.MAX_VALUE, null);
        when(repository.findByArtifactId("art-1")).thenReturn(ready);

        ArtifactException error = assertThrows(
                ArtifactException.class,
                () -> service.openDownload("demo", "bob", "art-1"));

        assertEquals(ArtifactException.Kind.NOT_FOUND, error.kind());
        verify(objects, never()).open(anyString());
    }

    @Test
    void fileNameCannotEscapeObjectPathOrChangeFixedExtension() {
        assertEquals("report.txt", ArtifactService.safeFileName("../report.json", ".txt"));
        assertEquals("download.csv", ArtifactService.safeFileName("\r\n", ".csv"));
        assertEquals("report.xlsx", ArtifactService.safeFileNamePreservingExtension("../report.XLSX"));
        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                ArtifactService.mimeTypeForFileName("report.xlsx"));
        assertEquals("text/markdown; charset=utf-8",
                ArtifactService.mimeTypeForFileName("report.md"));
    }

    private ArtifactRecord captureReservation() {
        ArgumentCaptor<ArtifactRepository.ReservationRequest> captor =
                ArgumentCaptor.forClass(ArtifactRepository.ReservationRequest.class);
        verify(repository).reserve(captor.capture());
        return record(captor.getValue(), ArtifactService.STATUS_READY);
    }

    private static ArtifactToolContext context() {
        return new ArtifactToolContext("demo", "child", "alice", "s1", "turn-1", "run-1");
    }

    private static ArtifactRecord record(
            ArtifactRepository.ReservationRequest request,
            String status) {
        return new ArtifactRecord(
                request.artifactId(), request.turnId(), request.runId(),
                request.rootAgentName(), request.producerAgentName(),
                request.ownerId(), request.sessionId(), request.fileName(),
                request.mimeType(), request.sizeBytes(), request.sha256(),
                request.storageBucket(), request.storageKey(), null,
                status, request.operationKey(), request.createdAtMs(),
                null, null, null);
    }
}
