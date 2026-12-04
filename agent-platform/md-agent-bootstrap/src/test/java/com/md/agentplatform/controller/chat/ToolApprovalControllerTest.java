package com.md.agentplatform.controller.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.server.agent.AgentManager;
import com.md.agentplatform.server.chat.ChatStreamEvent;
import com.md.agentplatform.server.chat.ChatStreamService;
import com.md.agentplatform.server.chat.ToolApprovalView;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 普通用户发起 -> 挂起 -> 管理员审批 -> 以原身份继续。 */
class ToolApprovalControllerTest {

    private static final String AGENT = "approval_probe_agent";

    @Test
    void ordinaryUserCallCanBeApprovedByAdministratorAndResume() {
        ToolUseBlock toolCall = new ToolUseBlock(
                "call-approval", "dangerous_delete", Map.of("path", "/tmp/demo"));
        AtomicInteger calls = new AtomicInteger();
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name);
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<io.agentscope.core.message.Msg> msgs,
                                           RuntimeContext ctx) {
                if (calls.incrementAndGet() == 1) {
                    return Flux.just(new RequireUserConfirmEvent("reply-e2e", List.of(toolCall)));
                }
                assertEquals("ordinary-user", ctx.getUserId(),
                        "管理员审批不能替换原申请人身份");
                assertEquals("session-e2e", ctx.getSessionId());
                return Flux.just(new TextBlockDeltaEvent("run-e2e", "block-e2e", "审批后继续执行"));
            }
        };

        ChatStreamService service = new ChatStreamService(manager);
        List<ChatStreamEvent> waiting = service.chat(
                AGENT, "执行危险操作", "session-e2e", "ordinary-user")
                .collectList()
                .block();
        assertTrue(waiting.stream().anyMatch(event -> ChatStreamEvent.TYPE_CONFIRM.equals(event.type())));
        String confirmationId = String.valueOf(
                waiting.stream()
                        .filter(event -> ChatStreamEvent.TYPE_CONFIRM.equals(event.type()))
                        .findFirst()
                        .orElseThrow()
                        .data()
                        .get("confirmationId"));

        AgentChatController chatController =
                new AgentChatController(service, new ObjectMapper(), 60_000);
        ToolApprovalController approvalController =
                new ToolApprovalController(service, chatController, false);

        ResponseEntity<?> pendingResponse = approvalController.list(null);
        @SuppressWarnings("unchecked")
        List<ToolApprovalView> pending = (List<ToolApprovalView>) pendingResponse.getBody();
        assertEquals(1, pending.size());
        assertEquals("ordinary-user", pending.get(0).userId());

        ResponseEntity<?> decisionResponse = approvalController.decide(
                confirmationId,
                new ToolApprovalController.ApprovalDecisionRequest(
                        List.of(new ToolApprovalController.ToolDecision("call-approval", true)),
                        "admin approved"),
                null,
                "admin");
        @SuppressWarnings("unchecked")
        Flux<ServerSentEvent<String>> frames =
                (Flux<ServerSentEvent<String>>) decisionResponse.getBody();
        List<ServerSentEvent<String>> resumed = frames.collectList().block();

        assertFalse(resumed.isEmpty());
        assertTrue(resumed.stream().anyMatch(frame ->
                frame.data() != null && frame.data().contains("审批后继续执行")));
        assertTrue(service.pendingApprovals().isEmpty());
    }
}
