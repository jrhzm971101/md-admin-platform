package com.md.agentplatform.server.service.impl;

import com.md.agentplatform.model.rag.RagDocument;
import com.md.agentplatform.model.rag.RagIngestionResult;
import com.md.agentplatform.server.config.RagProperties;
import com.md.agentplatform.server.rag.RagIndexRequest;
import com.md.agentplatform.server.rag.RagIndexer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        when(indexer.index(any())).thenReturn(new RagIngestionResult(
                true, "doc-1", "shared", 1, "ok"));
        RagIngestionServiceImpl service =
                new RagIngestionServiceImpl(indexer, new RagProperties());
        Path source = tempDir.resolve("shared.md");
        Files.writeString(source, "# 共享知识\n\n所有平台用户可以检索这段内容。");

        RagIngestionResult result =
                service.ingestPath(source, "shared.md", "owner-1", "张三");

        ArgumentCaptor<RagIndexRequest> request =
                ArgumentCaptor.forClass(RagIndexRequest.class);
        verify(indexer).index(request.capture());
        assertTrue(result.success());
        assertEquals("owner-1", request.getValue().ownerUserId());
        assertEquals("张三", request.getValue().ownerName());
        assertEquals("shared.md", request.getValue().titleBase());
        assertEquals("shared.md", request.getValue().sourceName());
        assertEquals(RagDocument.VISIBILITY_PUBLIC, request.getValue().visibility());
        assertEquals(List.of(), request.getValue().allowedUserKeys());
    }
}
