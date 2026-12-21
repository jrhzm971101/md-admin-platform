package com.md.agentplatform.server.service.impl;

import com.md.agentplatform.model.rag.RagIngestionResult;
import com.md.agentplatform.model.rag.RagIngestionTaskStatus;
import com.md.agentplatform.model.rag.response.RagIngestionTaskView;
import com.md.agentplatform.server.config.RagProperties;
import com.md.agentplatform.server.rag.RagIngestionProgress;
import com.md.agentplatform.server.rag.RagResourceStorage;
import com.md.agentplatform.server.service.RagIngestionService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.springframework.web.server.ResponseStatusException;

class RagIngestionTaskServiceImplTest {

    @TempDir
    Path tempDir;

    @Test
    void uploadRunsAsynchronouslyAndPersistsEveryProcessingStage() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL(
                "jdbc:h2:mem:rag-task-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        RagIngestionService ingestion = mock(RagIngestionService.class);
        List<RagIngestionTaskStatus> stages = new ArrayList<>();
        CountDownLatch workerBlocked = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        when(ingestion.ingestPath(
                any(Path.class),
                eq("异步文档.txt"),
                eq("user-1"),
                eq("张三"),
                any(RagIngestionProgress.class)))
                .thenAnswer(invocation -> {
                    Path stagingPath = invocation.getArgument(0);
                    assertEquals("source.txt", stagingPath.getFileName().toString());
                    assertFalse(stagingPath.toString().contains("异步文档"));
                    workerBlocked.countDown();
                    assertTrue(releaseWorker.await(5, TimeUnit.SECONDS));
                    RagIngestionProgress progress = invocation.getArgument(4);
                    for (RagIngestionTaskStatus stage : List.of(
                            RagIngestionTaskStatus.PARSING,
                            RagIngestionTaskStatus.ANALYZING_MEDIA,
                            RagIngestionTaskStatus.EMBEDDING,
                            RagIngestionTaskStatus.INDEXING)) {
                        stages.add(stage);
                        progress.stage(stage, "stage-" + stage.name());
                    }
                    return new RagIngestionResult(
                            true, "doc-1", "异步文档.txt", 3, "入库成功");
                });
        @SuppressWarnings("unchecked")
        ObjectProvider<RagResourceStorage> storageProvider = mock(ObjectProvider.class);
        RagResourceStorage storage = mock(RagResourceStorage.class);
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        RagProperties ragProperties = new RagProperties();
        ragProperties.setIngestionStagingDir(tempDir.resolve("staging").toString());
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(4);
        executor.initialize();
        try {
            RagIngestionTaskServiceImpl service = new RagIngestionTaskServiceImpl(
                    dataSource,
                    storageProvider,
                    ragProperties,
                    ingestion,
                    executor);
            Path uploaded = Files.writeString(tempDir.resolve("source-input.txt"), "异步文档");

            RagIngestionTaskView task =
                    service.enqueueUpload(uploaded, "异步文档.txt", "user-1", "张三");
            assertEquals(RagIngestionTaskStatus.QUEUED, task.status());
            assertEquals("异步文档.txt", task.sourceName());
            assertTrue(workerBlocked.await(2, TimeUnit.SECONDS));
            verifyNoInteractions(storage);

            releaseWorker.countDown();
            RagIngestionTaskView finished = awaitTerminal(service, task.taskId());
            assertEquals(RagIngestionTaskStatus.SUCCEEDED, finished.status());
            assertEquals(3, finished.chunksIndexed());
            assertEquals("doc-1", finished.documentId());
            assertEquals(stages, List.of(
                    RagIngestionTaskStatus.PARSING,
                    RagIngestionTaskStatus.ANALYZING_MEDIA,
                    RagIngestionTaskStatus.EMBEDDING,
                    RagIngestionTaskStatus.INDEXING));
            Path stagingFile =
                    tempDir.resolve("staging").resolve(task.taskId()).resolve("source.txt");
            long cleanupDeadline = System.currentTimeMillis() + 2_000;
            while (Files.exists(stagingFile) && System.currentTimeMillis() < cleanupDeadline) {
                Thread.sleep(20);
            }
            assertTrue(Files.notExists(stagingFile));
        } finally {
            executor.shutdown();
        }
    }

    @Test
    void oversizedUploadIsRejectedBeforeStagingAndTaskCreation() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL(
                "jdbc:h2:mem:rag-task-limit-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        RagIngestionService ingestion = mock(RagIngestionService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<RagResourceStorage> storageProvider = mock(ObjectProvider.class);
        RagResourceStorage storage = mock(RagResourceStorage.class);
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        RagProperties ragProperties = new RagProperties();
        ragProperties.setMaxFileBytes(4);
        ragProperties.setIngestionStagingDir(tempDir.resolve("staging").toString());
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.initialize();
        try {
            RagIngestionTaskServiceImpl service = new RagIngestionTaskServiceImpl(
                    dataSource,
                    storageProvider,
                    ragProperties,
                    ingestion,
                    executor);
            Path uploaded = tempDir.resolve("large.mp4");
            Files.write(uploaded, new byte[]{1, 2, 3, 4, 5});

            ResponseStatusException error = assertThrows(
                    ResponseStatusException.class,
                    () -> service.enqueueUpload(uploaded, "large.mp4", "user-1", "张三"));

            assertEquals(413, error.getStatusCode().value());
            verify(storage, never()).put(any(Path.class), anyString(), anyString(), anyString());
            assertEquals(0, service.list("user-1", false, 1, 20).total());
        } finally {
            executor.shutdown();
        }
    }

    @Test
    void outOfMemoryDuringParsingMarksTaskFailedWithFriendlyReason() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL(
                "jdbc:h2:mem:rag-task-oom-" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        RagIngestionService ingestion = mock(RagIngestionService.class);
        when(ingestion.ingestPath(
                any(Path.class), anyString(), anyString(), anyString(), any(RagIngestionProgress.class)))
                .thenThrow(new OutOfMemoryError("Java heap space"));
        @SuppressWarnings("unchecked")
        ObjectProvider<RagResourceStorage> storageProvider = mock(ObjectProvider.class);
        RagResourceStorage storage = mock(RagResourceStorage.class);
        when(storageProvider.getIfAvailable()).thenReturn(storage);
        RagProperties ragProperties = new RagProperties();
        ragProperties.setIngestionStagingDir(tempDir.resolve("oom-staging").toString());
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.initialize();
        try {
            RagIngestionTaskServiceImpl service = new RagIngestionTaskServiceImpl(
                    dataSource, storageProvider, ragProperties, ingestion, executor);
            Path uploaded = Files.writeString(tempDir.resolve("oom-source.pdf"), "pdf");

            RagIngestionTaskView task =
                    service.enqueueUpload(uploaded, "oom.pdf", "user-1", "张三");
            RagIngestionTaskView finished = awaitTerminal(service, task.taskId());

            assertEquals(RagIngestionTaskStatus.FAILED, finished.status());
            assertEquals("文件结构较复杂或页面过大，当前环境无法解析，请联系管理员",
                    finished.errorMessage());
        } finally {
            executor.shutdown();
        }
    }

    private static RagIngestionTaskView awaitTerminal(
            RagIngestionTaskServiceImpl service, String taskId) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000;
        RagIngestionTaskView current = service.get(taskId, "user-1", false);
        while (!current.status().terminal() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            current = service.get(taskId, "user-1", false);
        }
        return current;
    }
}
