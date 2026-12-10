package com.md.agentplatform.server.tool.rag;

import com.md.agentplatform.server.service.IntelligentRetrievalService;
import com.md.agentplatform.server.service.RagIngestionService;
import com.md.agentplatform.server.service.WikiSyncService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagToolRegistrationTest {

    @Test
    void runtimeContextIsInjectedButNotExposedAsLlmArgument() {
        IntelligentRetrievalService retrieval = mock(IntelligentRetrievalService.class);
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new RagIntelligentRetrievalTool(retrieval));
        toolkit.registerTool(new RagDocumentProcessingTool(
                mock(RagIngestionService.class)));
        toolkit.registerTool(new WikiSyncTool(mock(WikiSyncService.class)));

        assertNotNull(toolkit.getTool("intelligent-retrieval"));
        assertNotNull(toolkit.getTool("rag-document-processing"));
        assertNotNull(toolkit.getTool("wiki-sync"));
        assertFalse(toolkit.getTool("intelligent-retrieval")
                .getParameters().toString().contains("runtimeContext"));
        assertFalse(toolkit.getTool("rag-document-processing")
                .getParameters().toString().contains("runtimeContext"));
        assertFalse(toolkit.getTool("wiki-sync")
                .getParameters().toString().contains("runtimeContext"));
    }

    @Test
    void toolUsesRuntimeContextUserIdForRetrieval() {
        IntelligentRetrievalService retrieval = mock(IntelligentRetrievalService.class);
        when(retrieval.search("问题", "user-1", 20)).thenReturn(List.of());
        RagIntelligentRetrievalTool tool = new RagIntelligentRetrievalTool(retrieval);

        RuntimeContext context = RuntimeContext.builder().userId("user-1").build();
        tool.search("问题", context);

        verify(retrieval).search("问题", "user-1", 20);
    }
}
