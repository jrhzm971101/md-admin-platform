package com.md.agentplatform.controller.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.chat.request.ApprovalDecisionRequest;
import com.md.agentplatform.model.chat.request.ApprovalToolDecision;
import com.md.agentplatform.server.agent.AgentManager;
import com.md.agentplatform.server.chat.ApprovalPolicyResolver;
import com.md.agentplatform.server.chat.PendingConfirmationStore;
import com.md.agentplatform.model.chat.response.ChatStreamEvent;
import com.md.agentplatform.model.chat.response.ToolApprovalDecisionResult;
import com.md.agentplatform.model.chat.model.ApprovalMode;
import com.md.agentplatform.server.chat.ChatStreamService;
import com.md.agentplatform.model.chat.response.ToolApprovalView;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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

        ApprovalPolicyResolver policyResolver = mock(ApprovalPolicyResolver.class);
        when(policyResolver.resolve(eq(AGENT), anyList())).thenReturn(ApprovalMode.ADMIN);
        ChatStreamService service = new ChatStreamService(
                manager, PendingConfirmationStore.inMemory(), null, policyResolver, Runnable::run);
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
        ToolApprovalController approvalController = new ToolApprovalController(service);

        List<ToolApprovalView> pending = approvalController.list(100);
        assertEquals(1, pending.size());
        assertEquals("ordinary-user", pending.get(0).userId());

        ResponseEntity<ToolApprovalDecisionResult> decisionResponse = approvalController.decide(
                confirmationId,
                new ApprovalDecisionRequest(
                        List.of(new ApprovalToolDecision("call-approval", true)),
                        "admin approved"),
                null,
                "admin");
        assertTrue(decisionResponse.getBody() != null);
        assertEquals("ACCEPTED", decisionResponse.getBody().status());
        assertEquals("APPROVED", decisionResponse.getBody().decision());
        assertTrue(service.pendingApprovals().isEmpty());
        List<ToolApprovalView> history = approvalController.list(100);
        assertEquals(1, history.size());
        assertEquals("CONSUMED", history.get(0).status());
        assertEquals("APPROVED", history.get(0).decision());
        assertEquals("admin", history.get(0).decisionBy());
        assertEquals("admin approved", history.get(0).decisionNote());
        assertEquals("COMPLETED", history.get(0).resumeStatus());
    }

    @Test
    void approvalActorUsesPreferredUsernameInsteadOfSubject() {
        ChatStreamService service = mock(ChatStreamService.class);
        when(service.submitApprovalDecision(
                eq("confirmation-1"), anyList(), eq("alice"), eq("approved")))
                .thenReturn(new ToolApprovalDecisionResult(
                        "confirmation-1", "ACCEPTED", "APPROVED", "SCHEDULED", "已提交"));
        ToolApprovalController controller = new ToolApprovalController(service);
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("5")
                .claim("preferred_username", "alice")
                .build();

        controller.decide(
                "confirmation-1",
                new ApprovalDecisionRequest(
                        List.of(new ApprovalToolDecision("call-1", true)),
                        "approved"),
                jwt,
                "forged-operator");

        verify(service).submitApprovalDecision(
                eq("confirmation-1"), anyList(), eq("alice"), eq("approved"));
    }
}
