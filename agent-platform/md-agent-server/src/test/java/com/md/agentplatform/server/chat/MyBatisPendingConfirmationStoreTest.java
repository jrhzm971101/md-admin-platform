package com.md.agentplatform.server.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.chat.entity.AgentConfirmationEntity;
import com.md.agentplatform.model.chat.model.ApprovalMode;
import io.agentscope.core.message.ToolCallState;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MyBatisPendingConfirmationStoreTest {

    private static final long NOW = 1_800_000_000_000L;

    @Test
    void createPersistsImmutableToolSnapshotAndRunIdentity() {
        PendingConfirmationMapper mapper = mock(PendingConfirmationMapper.class);
        PendingConfirmationToolCodec codec =
                new PendingConfirmationToolCodec(new ObjectMapper());
        MyBatisPendingConfirmationStore store = new MyBatisPendingConfirmationStore(mapper, codec);
        when(mapper.insert(any(AgentConfirmationEntity.class))).thenReturn(1);
        ToolUseBlock call = new ToolUseBlock("call-1", "delete_pod", Map.of("name", "pod-a"));

        PendingConfirmation created = store.create(
                "agent", "session", "user", ApprovalMode.ADMIN,
                "run-1", "reply-1", List.of(call));

        assertEquals("run-1", created.runId());
        assertEquals("reply-1", created.replyId());
        assertEquals(ApprovalMode.ADMIN, created.approvalMode());
        assertEquals("delete_pod", created.toolCalls().get(0).getName());

        ArgumentCaptor<AgentConfirmationEntity> row = ArgumentCaptor.forClass(AgentConfirmationEntity.class);
        verify(mapper).insert(row.capture());
        assertEquals("PENDING", row.getValue().getStatus());
        assertEquals("run-1", row.getValue().getRunId());
        assertEquals("agent", row.getValue().getAgentName());
        assertEquals("ADMIN", row.getValue().getApprovalMode());
        assertEquals("call-1", codec.decode(row.getValue().getToolCallsJson()).get(0).getId());
    }

    @Test
    void userConfirmationAtomicallyConsumesPendingTicket() {
        PendingConfirmationMapper mapper = mock(PendingConfirmationMapper.class);
        PendingConfirmationToolCodec codec =
                new PendingConfirmationToolCodec(new ObjectMapper());
        AgentConfirmationEntity row = row(codec);
        when(mapper.selectById("cfm-1")).thenReturn(row);
        when(mapper.consume(eq("cfm-1"), anyLong(), anyString(), eq("USER"))).thenReturn(1);
        MyBatisPendingConfirmationStore store = new MyBatisPendingConfirmationStore(mapper, codec);

        PendingConfirmation taken = store.take("cfm-1", "agent", "session", "user");

        assertEquals("run-1", taken.runId());
        assertEquals(ToolCallState.ASKING, taken.toolCalls().get(0).getState());
    }

    @Test
    void approvalCenterCanConsumeWithoutChangingOriginalIdentity() {
        PendingConfirmationMapper mapper = mock(PendingConfirmationMapper.class);
        PendingConfirmationToolCodec codec =
                new PendingConfirmationToolCodec(new ObjectMapper());
        AgentConfirmationEntity row = row(codec);
        when(mapper.selectById("cfm-1")).thenReturn(row);
        when(mapper.consume(eq("cfm-1"), anyLong(), eq("approval-center"), eq("APPROVAL")))
                .thenReturn(1);
        MyBatisPendingConfirmationStore store = new MyBatisPendingConfirmationStore(mapper, codec);

        PendingConfirmation taken = store.takeForApproval("cfm-1");

        assertEquals("user", taken.userId());
        assertEquals("session", taken.sessionId());
    }

    @Test
    void concurrentConsumeLosesConditionally() {
        PendingConfirmationMapper mapper = mock(PendingConfirmationMapper.class);
        PendingConfirmationToolCodec codec =
                new PendingConfirmationToolCodec(new ObjectMapper());
        AgentConfirmationEntity row = row(codec);
        when(mapper.selectById("cfm-1")).thenReturn(row);
        when(mapper.consume(eq("cfm-1"), anyLong(), anyString(), eq("USER"))).thenReturn(0);
        MyBatisPendingConfirmationStore store = new MyBatisPendingConfirmationStore(mapper, codec);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> store.take("cfm-1", "agent", "session", "user"));

        assertEquals("确认请求已被其他请求处理", error.getMessage());
    }

    @Test
    void wrongSessionIsRejectedBeforeConsume() {
        PendingConfirmationMapper mapper = mock(PendingConfirmationMapper.class);
        PendingConfirmationToolCodec codec =
                new PendingConfirmationToolCodec(new ObjectMapper());
        when(mapper.selectById("cfm-1")).thenReturn(row(codec));
        MyBatisPendingConfirmationStore store = new MyBatisPendingConfirmationStore(mapper, codec);

        assertThrows(IllegalArgumentException.class,
                () -> store.take("cfm-1", "agent", "other-session", "user"));
    }

    private static AgentConfirmationEntity row(PendingConfirmationToolCodec codec) {
        AgentConfirmationEntity row = new AgentConfirmationEntity();
        row.setConfirmationId("cfm-1");
        row.setRunId("run-1");
        row.setAgentName("agent");
        row.setUserId("user");
        row.setSessionId("session");
        row.setReplyId("reply-1");
        row.setApprovalMode("SELF");
        row.setToolCallsJson(codec.encode(List.of(new ToolUseBlock(
                "call-1", "delete_pod", Map.of("name", "pod-a"), null, Map.of(),
                ToolCallState.ASKING))));
        row.setStatus("PENDING");
        row.setCreatedAtMs(NOW);
        row.setExpiresAtMs(NOW + 60_000);
        row.setVersion(0L);
        return row;
    }
}
