package com.md.agentplatform.server.service.impl;

import com.md.agentplatform.model.rag.RagDocument;
import com.md.agentplatform.model.rag.RagIngestionResult;
import com.md.agentplatform.server.config.RagProperties;
import com.md.agentplatform.server.rag.RagIndexRequest;
import com.md.agentplatform.server.rag.RagIndexer;
import com.md.agentplatform.server.rag.RagChunk;
import com.md.agentplatform.server.rag.RagMultimodalDocumentProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagIngestionServiceImplTest {

    @TempDir
    Path tempDir;

    @Test
    void uploadedKnowledgeIsPublicWhileOwnerRemainsRecordedForMaintenance() throws Exception {
        RagIndexer indexer = mock(RagIndexer.class);
        when(indexer.index(any(), any())).thenReturn(new RagIngestionResult(
                true, "doc-1", "shared", 1, "ok"));
        RagMultimodalDocumentProcessor processor = mock(RagMultimodalDocumentProcessor.class);
        when(processor.process(any(), any(), any(), any()))
                .thenReturn(List.of(RagChunk.text("所有平台用户可以检索这段内容。")));
        RagIngestionServiceImpl service =
                new RagIngestionServiceImpl(indexer, new RagProperties(), processor);
        Path source = tempDir.resolve("shared.md");
        Files.writeString(source, "# 共享知识\n\n所有平台用户可以检索这段内容。");

        RagIngestionResult result =
                service.ingestPath(source, "shared.md", "owner-1", "张三");

        ArgumentCaptor<RagIndexRequest> request =
                ArgumentCaptor.forClass(RagIndexRequest.class);
        verify(indexer).index(request.capture(), any());
        assertTrue(result.success());
        assertEquals("owner-1", request.getValue().ownerUserId());
        assertEquals("张三", request.getValue().ownerName());
        assertEquals("shared.md", request.getValue().titleBase());
        assertEquals("shared.md", request.getValue().sourceName());
        assertEquals(RagDocument.VISIBILITY_PUBLIC, request.getValue().visibility());
        assertEquals(List.of(), request.getValue().allowedUserKeys());
    }

    @Test
    void uploadedFileExceedingConfiguredLimitIsRejectedBeforeParsing() throws Exception {
        RagIndexer indexer = mock(RagIndexer.class);
        RagMultimodalDocumentProcessor processor = mock(RagMultimodalDocumentProcessor.class);
        RagProperties properties = new RagProperties();
        properties.setMaxFileBytes(4);
        RagIngestionServiceImpl service =
                new RagIngestionServiceImpl(indexer, properties, processor);
        Path source = tempDir.resolve("large.mp4");
        Files.write(source, new byte[]{1, 2, 3, 4, 5});

        RagIngestionResult result =
                service.ingestPath(source, "large.mp4", "owner-1", "张三");

        assertFalse(result.success());
        assertTrue(result.message().contains("文件大小不合法"));
        verify(processor, org.mockito.Mockito.never()).process(any(), any(), any());
    }
}
