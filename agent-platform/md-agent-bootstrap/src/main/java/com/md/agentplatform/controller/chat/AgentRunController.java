package com.md.agentplatform.controller.chat;

import com.md.agentplatform.model.runtime.request.CancelRunRequest;
import com.md.agentplatform.model.runtime.response.AgentRunExecutionView;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.server.runtime.AgentRunCancellationService;
import com.md.agentplatform.server.runtime.AgentRunControlException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.Map;

/**
 * Agent 执行控制 API：查询状态与请求停止。
 *
 * <ul>
 *   <li>GET  /api/agents/{agentId}/runs/{runId}        查询当前执行状态</li>
 *   <li>POST /api/agents/{agentId}/runs/{runId}/cancel 请求停止</li>
 * </ul>
 *
 * <p>只有 run 的原发起人可以操作。安全开启时身份来自 JWT；本地安全关闭时
 * 才允许请求体里的 {@code userId} 作为控制台身份。
 */
@RestController
@RequestMapping("/api/agents")
public class AgentRunController {

    private final AgentRunCancellationService cancellationService;
    private final DataRoleAccessService authorization;

    public AgentRunController(
            AgentRunCancellationService cancellationService,
            DataRoleAccessService authorization) {
        this.cancellationService = cancellationService;
        this.authorization = authorization;
    }

    @GetMapping(value = "/{agentId}/runs/{runId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use') and " +
            "@resourceAccessAuthorizer.requireAgentInvocation(authentication, #agentId)")
    public Mono<ResponseEntity<?>> status(
            @PathVariable("agentId") String agentId,
            @PathVariable("runId") String runId,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        try {
            String requester = requester(operator, null);
            return Mono.just(ResponseEntity.ok(
                    cancellationService.status(agentId, runId, requester)));
        } catch (AgentRunControlException e) {
            return Mono.just(failure(e));
        }
    }

    @PostMapping(value = "/{agentId}/runs/{runId}/cancel", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use') and " +
            "@resourceAccessAuthorizer.requireAgentInvocation(authentication, #agentId)")
    public Mono<ResponseEntity<?>> cancel(
            @PathVariable("agentId") String agentId,
            @PathVariable("runId") String runId,
            @RequestBody(required = false) CancelRunRequest request,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        try {
            String requester = requester(operator, request == null ? null : request.userId());
            AgentRunExecutionView view = cancellationService.cancel(
                    agentId, runId, requester, request == null ? null : request.reason());
            return Mono.just(ResponseEntity
                    .status(view.terminal() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                    .body(view));
        } catch (AgentRunControlException e) {
            return Mono.just(failure(e));
        }
    }

    private String requester(String operator, String fallback) {
        return authorization == null
                ? (fallback == null || fallback.isBlank() ? "console" : fallback)
                : authorization.actor(operator, fallback);
    }

    private static ResponseEntity<?> failure(AgentRunControlException error) {
        HttpStatus status = error.kind() == AgentRunControlException.Kind.NOT_FOUND
                ? HttpStatus.NOT_FOUND
                : HttpStatus.FORBIDDEN;
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", error.getMessage()));
    }
}
