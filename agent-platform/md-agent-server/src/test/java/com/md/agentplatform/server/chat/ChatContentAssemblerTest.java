package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.request.ChatContentPart;
import com.md.agentplatform.model.chat.request.ChatRequest;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.DocumentBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.TextBlock;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ChatContentAssemblerTest {

    private final ChatContentAssembler assembler = new ChatContentAssembler();

    @Test
    void buildsTextImageAndDocumentBlocksInOneUserMessage() {
        String payload = Base64.getEncoder().encodeToString(
                "multimodal".getBytes(StandardCharsets.UTF_8));
        ChatRequest request = new ChatRequest(
                "请分析附件",
                List.of(
                        new ChatContentPart(
                                "image-1", "IMAGE", null, "screen.png",
                                "image/png", payload, 10L),
                        new ChatContentPart(
                                "image-2", "IMAGE", null, "diagram.jpg",
                                "image/jpeg", payload, 10L),
                        new ChatContentPart(
                                "doc-1", "DOCUMENT", null, "report.pdf",
                                "application/pdf", payload, 10L),
                        new ChatContentPart(
                                "doc-2", "DOCUMENT", null, "notes.txt",
                                "text/plain", payload, 10L)),
                "session",
                "user");

        List<ContentBlock> blocks = assembler.assemble(request);

        assertEquals(5, blocks.size());
        assertEquals("请分析附件", assertInstanceOf(TextBlock.class, blocks.get(0)).getText());
        assertInstanceOf(ImageBlock.class, blocks.get(1));
        assertInstanceOf(ImageBlock.class, blocks.get(2));
        DocumentBlock document = assertInstanceOf(DocumentBlock.class, blocks.get(3));
        assertEquals("report.pdf", document.getName());
        assertEquals("application/pdf", document.getMimeType());
        assertEquals("notes.txt",
                assertInstanceOf(DocumentBlock.class, blocks.get(4)).getName());
    }

    @Test
    void acceptsAttachmentOnlyMessage() {
        String payload = Base64.getEncoder().encodeToString(
                "image".getBytes(StandardCharsets.UTF_8));
        ChatRequest request = new ChatRequest(
                "",
                List.of(new ChatContentPart(
                        "image-1", "IMAGE", null, "screen.png",
                        "image/png", payload, 5L)),
                "session",
                "user");

        List<ContentBlock> blocks = assembler.assemble(request);

        assertEquals(1, blocks.size());
        assertInstanceOf(ImageBlock.class, blocks.get(0));
    }

    @Test
    void rejectsAudioUntilTheVoicePipelineIsImplemented() {
        ChatRequest request = new ChatRequest(
                "",
                List.of(new ChatContentPart(
                        "audio-1", "AUDIO", null, "voice.wav",
                        "audio/wav", "AAAA", 3L)),
                "session",
                "user");

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> assembler.assemble(request));

        assertEquals("不支持的消息类型: AUDIO", error.getMessage());
    }
}
