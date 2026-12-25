package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.request.ChatContentPart;
import com.md.agentplatform.model.state.response.AgentStateViews;
import com.md.agentplatform.server.config.ChatAttachmentProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChatAttachmentArchiveServiceTest {

    @Test
    void archivesImageAndDocumentAndRebuildsPresignedHistory() {
        JdbcTemplate jdbc = jdbc();
        FakeStore store = new FakeStore();
        ChatAttachmentArchiveService service = service(jdbc, store);
        ChatContentPart image = part("img-1", "IMAGE", "截图.png", "image/png", "image-bytes");
        ChatContentPart document = part(
                "doc-1", "DOCUMENT", "需求方案.md", "text/markdown", "# requirement");

        service.archiveUserParts("arc-message", "admin", "console-1", List.of(image, document));
        service.archiveUserParts("arc-message", "admin", "console-1", List.of(image, document));

        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM md_chat_archive_attachment", Integer.class));
        assertEquals(2, store.puts.get(), "同一附件重复归档应跳过，不重复上传");
        Map<String, List<AgentStateViews.Message.Attachment>> result =
                service.byMessageIds(List.of("arc-message"));
        List<AgentStateViews.Message.Attachment> rows = result.get("arc-message");
        assertEquals(2, rows.size());
        assertEquals("IMAGE", rows.get(0).type());
        assertEquals("截图.png", rows.get(0).name());
        assertEquals("DOCUMENT", rows.get(1).type());
        assertEquals("需求方案.md", rows.get(1).name());
        assertTrue(rows.get(0).available());
        assertNotNull(rows.get(0).url());
        assertTrue(rows.get(0).url().startsWith("https://tos.example/"));
    }

    @Test
    void keepsVisibleMetadataWhenObjectStoreIsUnavailable() {
        JdbcTemplate jdbc = jdbc();
        ChatAttachmentArchiveService service = service(jdbc, null);

        service.archiveUserParts("arc-message", "admin", "console-1",
                List.of(part("img-1", "IMAGE", "a.jpg", "image/jpeg", "jpeg")));

        AgentStateViews.Message.Attachment attachment =
                service.byMessageIds(List.of("arc-message"))
                        .get("arc-message").get(0);
        assertEquals("UNAVAILABLE", jdbc.queryForObject(
                "SELECT status FROM md_chat_archive_attachment", String.class));
        assertEquals("a.jpg", attachment.name());
        assertFalse(attachment.available());
    }

    private static ChatContentPart part(
            String id, String type, String name, String mimeType, String content) {
        String base64 = Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8));
        return new ChatContentPart(
                id, type, null, name, mimeType, base64,
                (long) content.getBytes(StandardCharsets.UTF_8).length);
    }

    @SuppressWarnings("unchecked")
    private static ChatAttachmentArchiveService service(
            JdbcTemplate jdbc, ChatAttachmentObjectStore store) {
        ObjectProvider<ChatAttachmentObjectStore> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(store);
        ChatAttachmentProperties properties = new ChatAttachmentProperties();
        properties.setPrefix("md-agent-platform/chat-attachments");
        return new ChatAttachmentArchiveService(jdbc, provider, properties);
    }

    private static JdbcTemplate jdbc() {
        return new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:attachments-" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", ""));
    }

    private static final class FakeStore implements ChatAttachmentObjectStore {
        private final AtomicInteger puts = new AtomicInteger();

        @Override
        public String bucket() {
            return "jinran";
        }

        @Override
        public void put(
                String key, byte[] content, String mimeType, String sha256, String fileName) {
            puts.incrementAndGet();
        }

        @Override
        public String presignedDownloadUrl(String key, long ttlSeconds) {
            return "https://tos.example/" + key;
        }

        @Override
        public void delete(String key) {
        }
    }
}
