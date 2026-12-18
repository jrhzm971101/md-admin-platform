package com.md.agentplatform.server.rag;

import com.md.agentplatform.server.config.RagMultimodalProperties;
import com.md.agentplatform.server.config.RagProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RagMultimodalDocumentProcessorTest {

    @TempDir
    Path tempDir;

    @Test
    void imageIsStoredThenOcrDescriptionIsIndexedWithResourceReference() throws Exception {
        RagResourceStorage storage = mock(RagResourceStorage.class);
        when(storage.put(any(byte[].class), anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> new RagResourceStorage.StoredResource(
                        "test-bucket",
                        invocation.getArgument(1),
                        "tos://test-bucket/" + invocation.getArgument(1)));
        when(storage.presignedUrl(anyString(), anyLong()))
                .thenReturn("https://tos.example/signed-image");
        ObjectProvider<RagResourceStorage> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(storage);
        RagVisualAnalyzer analyzer = mock(RagVisualAnalyzer.class);
        when(analyzer.analyze(anyString(), anyString()))
                .thenReturn(new RagVisualAnalyzer.RagVisualAnalysis(
                        "贷款审批流程图", "申请 初审 风控复核 放款"));
        RagVideoAnalyzer videos = mock(RagVideoAnalyzer.class);
        RagProperties rag = new RagProperties();
        RagMultimodalDocumentProcessor processor = new RagMultimodalDocumentProcessor(
                rag, new RagMultimodalProperties(), provider, analyzer, videos);

        Path image = tempDir.resolve("flow.png");
        BufferedImage buffered = new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(buffered, "png", image.toFile());

        List<RagChunk> chunks = processor.process(image, "flow.png", "doc-1");

        assertEquals(1, chunks.size());
        assertTrue(chunks.getFirst().content().contains("贷款审批流程图"));
        assertTrue(chunks.getFirst().content().contains("OCR：申请 初审 风控复核 放款"));
        assertEquals(1, chunks.getFirst().resources().size());
        assertEquals(
                "tos://test-bucket/" + chunks.getFirst().resources().getFirst().getStorageKey(),
                chunks.getFirst().resources().getFirst().getStorageUri());
        assertFalse(chunks.getFirst().resources().getFirst().getStorageUri().contains("signed"));
    }
}
