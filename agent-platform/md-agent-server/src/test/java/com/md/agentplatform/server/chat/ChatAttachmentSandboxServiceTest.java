package com.md.agentplatform.server.chat;

import com.md.agentplatform.server.config.SandboxProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.DocumentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxFileTransfer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class ChatAttachmentSandboxServiceTest {

    @Test
    void pdfAttachmentIsWrittenToWorkspaceAndTextSidecarIsCreated() throws Exception {
        byte[] pdf = samplePdf("PDF attachment smoke");
        Sandbox sandbox = mock(Sandbox.class,
                withSettings().extraInterfaces(SandboxFileTransfer.class));
        SandboxFileTransfer transfer = (SandboxFileTransfer) sandbox;
        when(sandbox.exec(any(RuntimeContext.class), anyString(), anyInt()))
                .thenReturn(new ExecResult(0, "", "", false));
        when(transfer.supportsFileTransfer(anyString())).thenReturn(true);
        Map<String, byte[]> uploaded = new LinkedHashMap<>();
        doAnswer(invocation -> {
            uploaded.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(transfer).uploadFile(anyString(), any(byte[].class));

        DocumentBlock document = DocumentBlock.builder()
                .source(new Base64Source(
                        "application/pdf",
                        Base64.getEncoder().encodeToString(pdf)))
                .id("doc-1")
                .name("跑批二阶段.pdf")
                .mimeType("application/pdf")
                .sizeBytes((long) pdf.length)
                .build();
        Msg message = Msg.builder()
                .role(MsgRole.USER)
                .content(List.of(
                        TextBlock.builder().text("你看一下文档").build(),
                        document))
                .build();
        ChatAttachmentSandboxService service =
                new ChatAttachmentSandboxService(new SandboxProperties());

        AgentInput rewritten = service.materialize(
                sandbox, RuntimeContext.empty(), new AgentInput(List.of(message)));

        List<?> blocks = rewritten.msgs().get(0).getContent();
        assertEquals(2, blocks.size());
        TextBlock guidance = assertInstanceOf(TextBlock.class, blocks.get(1));
        assertTrue(guidance.getText().contains(
                "/workspace/uploads/doc-1/跑批二阶段.pdf"));
        assertTrue(guidance.getText().contains(
                "/workspace/uploads/doc-1/跑批二阶段.pdf.extracted.txt"));
        assertEquals(pdf.length, uploaded.get(
                "/workspace/uploads/doc-1/跑批二阶段.pdf").length);
        String extracted = new String(
                uploaded.get("/workspace/uploads/doc-1/跑批二阶段.pdf.extracted.txt"),
                StandardCharsets.UTF_8);
        assertTrue(extracted.contains("PDF attachment smoke"));
    }

    private static byte[] samplePdf(String text) throws Exception {
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.newLineAtOffset(72, 720);
                stream.showText(text);
                stream.endText();
            }
            document.save(output);
            return output.toByteArray();
        }
    }
}
