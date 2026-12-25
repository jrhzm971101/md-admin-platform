package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.request.ChatContentPart;
import com.md.agentplatform.model.state.response.AgentStateViews;
import com.md.agentplatform.server.state.AgentStateAdminService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatMessageArchiveServiceTest {

    private JdbcTemplate jdbc;
    private AgentStateAdminService stateService;
    private ChatMessageArchiveService archive;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:archive-" + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        schema();
        stateService = mock(AgentStateAdminService.class);
        archive = new ChatMessageArchiveService(jdbc, stateService);
    }

    @Test
    void 一轮对话只归档用户输入和最终回答且重试幂等() {
        archive.beginTurn(
                "turn-1", "demo", "u1", "s1", "run-1", "帮我排查问题", "ctx-user");
        archive.beginTurn(
                "turn-1", "demo", "u1", "s1", "run-1", "重复投递不会多写", "ctx-user");
        archive.completeTurn(
                "turn-1", "demo", "u1", "s1", "run-1", "这是最终结论", "ctx-final");
        archive.completeTurn(
                "turn-1", "demo", "u1", "s1", "run-1", "重复最终帧", "ctx-final");

        List<AgentStateViews.Message> messages = archive.messages("demo", "u1", "s1", 40, null);
        assertEquals(List.of("USER", "ASSISTANT"), messages.stream().map(AgentStateViews.Message::role).toList());
        assertEquals(List.of("帮我排查问题", "这是最终结论"),
                messages.stream().map(AgentStateViews.Message::text).toList());
        assertEquals("ctx-user", jdbc.queryForObject(
                "SELECT context_message_id FROM md_chat_archive_message WHERE role = 'USER'", String.class));
        assertEquals("COMPLETED", jdbc.queryForObject(
                "SELECT status FROM md_chat_archive_turn WHERE turn_id = 'turn-1'", String.class));
    }

    @Test
    void 旧会话首次继续时迁移当前可见历史再追加新Turn() {
        when(stateService.resolveTable("demo")).thenReturn(new AgentStateViews.ResolvedTable("demo_state"));
        when(stateService.messages("demo_state", "u1:s-old", 500)).thenReturn(List.of(
                legacy("USER", "之前的问题", "old-u", "2026-12-18T01:00:00Z"),
                legacy("ASSISTANT", "之前的回答", "old-a", "2026-12-18T01:00:01Z")));

        archive.beginTurn(
                "turn-new", "demo", "u1", "s-old", "run-new", "继续追问", "new-u");

        List<AgentStateViews.Message> messages =
                archive.messages("demo", "u1", "s-old", 40, null);
        assertEquals(List.of("之前的问题", "之前的回答", "继续追问"),
                messages.stream().map(AgentStateViews.Message::text).toList());
        assertEquals(3, messages.size());
    }

    @Test
    void 归档分页按游标返回且保持时间正序() {
        archive.beginTurn("t1", "a", "u", "s", "r1", "一", "u1");
        archive.completeTurn("t1", "a", "u", "s", "r1", "答一", "a1");
        archive.beginTurn("t2", "a", "u", "s", "r2", "二", "u2");
        archive.completeTurn("t2", "a", "u", "s", "r2", "答二", "a2");

        List<AgentStateViews.Message> latest = archive.messages("a", "u", "s", 2, null);
        assertEquals(List.of("二", "答二"), latest.stream().map(AgentStateViews.Message::text).toList());
        List<AgentStateViews.Message> older =
                archive.messages("a", "u", "s", 2, latest.get(0).messageId());
        assertEquals(List.of("一", "答一"), older.stream().map(AgentStateViews.Message::text).toList());
    }

    @Test
    void 用户消息归档保存原始附件并在历史消息中恢复() {
        ChatAttachmentArchiveService attachments = mock(ChatAttachmentArchiveService.class);
        ReflectionTestUtils.setField(archive, "attachmentArchive", attachments);
        ChatContentPart part = new ChatContentPart(
                "doc-1", "DOCUMENT", null, "方案.md", "text/markdown", "IyByZXF1aXJlbWVudA==", 13L);

        archive.beginTurn(
                "turn-doc", "demo", "u1", "s1", "run-1", "看一下方案", "ctx-u", List.of(part));

        String userMessageId = jdbc.queryForObject(
                "SELECT message_id FROM md_chat_archive_message WHERE role='USER'", String.class);
        verify(attachments).archiveUserParts(
                eq(userMessageId), eq("u1"), eq("s1"), eq(List.of(part)));
        when(attachments.byMessageIds(anyList())).thenReturn(Map.of(
                userMessageId,
                List.of(new AgentStateViews.Message.Attachment(
                        "doc-1", "DOCUMENT", "方案.md", "text/markdown", 13,
                        "https://tos.example/doc", 1_900_000_000_000L, true))));

        AgentStateViews.Message message =
                archive.messages("demo", "u1", "s1", 40, null).get(0);

        assertEquals(1, message.attachments().size());
        assertEquals("方案.md", message.attachments().get(0).name());
        assertEquals("https://tos.example/doc", message.attachments().get(0).url());
    }

    @Test
    void 旧会话迁移时把仍在状态中的附件一并转存() {
        ChatAttachmentArchiveService attachments = mock(ChatAttachmentArchiveService.class);
        ReflectionTestUtils.setField(archive, "attachmentArchive", attachments);
        when(stateService.resolveTable("demo")).thenReturn(new AgentStateViews.ResolvedTable("demo_state"));
        when(stateService.messages("demo_state", "u1:s-old", 500)).thenReturn(List.of(
                new AgentStateViews.Message(
                        "USER", "看一下方案", "", List.of(), "2026-12-25T01:00:00Z",
                        "old-doc-message", "",
                        List.of(new AgentStateViews.Message.Attachment(
                                "doc-1", "DOCUMENT", "方案.md", "text/markdown", 13,
                                "data:text/markdown;base64,IyByZXF1aXJlbWVudA==", null, true)))));

        archive.beginTurn("turn-new", "demo", "u1", "s-old", "run-new", "继续", "new-u");

        verify(attachments).archiveUserParts(
                anyString(), eq("u1"), eq("s-old"),
                argThat(parts -> parts.size() == 1
                        && "方案.md".equals(parts.get(0).name())
                        && "IyByZXF1aXJlbWVudA==".equals(parts.get(0).data())));
    }

    private static AgentStateViews.Message legacy(String role, String text, String id, String time) {
        return new AgentStateViews.Message(role, text, "", List.of(), time, id, "");
    }

    private void schema() {
        jdbc.execute("""
                CREATE TABLE md_chat_archive_turn (
                  turn_id VARCHAR(160) PRIMARY KEY,
                  agent_name VARCHAR(255) NOT NULL,
                  owner_id VARCHAR(255) NOT NULL,
                  session_id VARCHAR(255) NOT NULL,
                  status VARCHAR(16) NOT NULL,
                  first_run_id VARCHAR(128) NOT NULL,
                  latest_run_id VARCHAR(128) NOT NULL,
                  created_at_ms BIGINT NOT NULL,
                  updated_at_ms BIGINT NOT NULL
                )
                """);
        jdbc.execute("""
                CREATE TABLE md_chat_archive_message (
                  archive_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                  message_id VARCHAR(96) NOT NULL UNIQUE,
                  turn_id VARCHAR(160),
                  agent_name VARCHAR(255) NOT NULL,
                  owner_id VARCHAR(255) NOT NULL,
                  session_id VARCHAR(255) NOT NULL,
                  role VARCHAR(16) NOT NULL,
                  kind VARCHAR(24) NOT NULL,
                  content CLOB NOT NULL,
                  content_format VARCHAR(16) NOT NULL,
                  run_id VARCHAR(128),
                  context_message_id VARCHAR(160),
                  created_at_ms BIGINT NOT NULL
                )
                """);
    }
}
