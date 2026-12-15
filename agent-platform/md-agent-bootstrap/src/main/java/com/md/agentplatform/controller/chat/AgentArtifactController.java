package com.md.agentplatform.controller.chat;

import com.md.agentplatform.model.chat.response.ChatArtifactView;
import com.md.agentplatform.server.artifact.ArtifactException;
import com.md.agentplatform.server.artifact.ArtifactService;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** 对话文件的鉴权查询与流式下载。 */
@RestController
@RequestMapping("/api/agents/{agentId}/chat")
@ConditionalOnProperty(
        prefix = "agent-platform.sandbox",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
@ConditionalOnProperty(
        prefix = "agent-platform.artifacts",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class AgentArtifactController {

    private static final String AGENT_AUTH =
            "@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use') and "
                    + "@resourceAccessAuthorizer.requireAgentInvocation(authentication, #agentId)";

    private final ArtifactService artifacts;
    private final DataRoleAccessService authorization;

    public AgentArtifactController(
            ArtifactService artifacts,
            DataRoleAccessService authorization) {
        this.artifacts = artifacts;
        this.authorization = authorization;
    }

    /** 当前主体、当前会话的文件；状态包含 READY / EXPIRED / DELETED，供历史恢复。 */
    @GetMapping("/sessions/{sessionId}/artifacts")
    @PreAuthorize(AGENT_AUTH)
    public Mono<List<ChatArtifactView>> list(
            @PathVariable("agentId") String agentId,
            @PathVariable("sessionId") String sessionId,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        String actor = actor(operator);
        return Mono.fromCallable(() -> artifacts.listSession(agentId, actor, sessionId))
                .subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * 下载由后端代理 TOS。浏览器必须先带 JWT 调到这里，拿到流后再落成本地文件，
     * 因此不会出现把私有对象地址或长期签名交给页面的情况。
     */
    @GetMapping("/artifacts/{artifactId}/download")
    @PreAuthorize(AGENT_AUTH)
    public Mono<ResponseEntity<Object>> download(
            @PathVariable("agentId") String agentId,
            @PathVariable("artifactId") String artifactId,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            ServerWebExchange exchange) {
        String actor = actor(operator);
        return Mono.fromCallable(() -> artifacts.openDownload(agentId, actor, artifactId))
                .subscribeOn(Schedulers.boundedElastic())
                .map(download -> {
                    InputStream content = download.content();
                    Flux<DataBuffer> body = DataBufferUtils.readInputStream(
                                    () -> content,
                                    exchange.getResponse().bufferFactory(),
                                    64 * 1024)
                            .subscribeOn(Schedulers.boundedElastic())
                            .doFinally(signal -> closeQuietly(content));
                    ResponseEntity<Object> response = ResponseEntity.ok()
                            .contentType(MediaType.parseMediaType(download.mimeType()))
                            .contentLength(download.sizeBytes())
                            .header(HttpHeaders.CONTENT_DISPOSITION,
                                    contentDisposition(download.fileName()))
                            .header("X-Content-Type-Options", "nosniff")
                            .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                            .body((Object) body);
                    return response;
                })
                .onErrorResume(ArtifactException.class,
                        error -> Mono.just(error(error)))
                .onErrorResume(error -> Mono.just(error(new ArtifactException(
                        ArtifactException.Kind.UNAVAILABLE, "文件下载失败，请稍后重试", error))));
    }

    private String actor(String operator) {
        return authorization == null
                ? operator == null || operator.isBlank() ? "console" : operator.trim()
                : authorization.actor(operator, "console");
    }

    private static ResponseEntity<Object> error(ArtifactException error) {
        HttpStatus status = switch (error.kind()) {
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case GONE -> HttpStatus.GONE;
            case INVALID, QUOTA -> HttpStatus.BAD_REQUEST;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", error.getMessage()));
    }

    static String contentDisposition(String fileName) {
        String normalized = fileName == null ? "download"
                : java.text.Normalizer.normalize(fileName, java.text.Normalizer.Form.NFC);
        StringBuilder ascii = new StringBuilder();
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (c >= 0x20 && c <= 0x7e && c != '"' && c != '\\' && c != ';') {
                ascii.append(c);
            } else {
                ascii.append('_');
            }
        }
        String fallback = ascii.toString().replaceAll("\\s+", " ").trim();
        if (fallback.isEmpty()) {
            fallback = "download";
        }
        String encoded = URLEncoder.encode(normalized, StandardCharsets.UTF_8)
                .replace("+", "%20");
        return "attachment; filename=\"" + fallback + "\"; filename*=UTF-8''" + encoded;
    }

    private static void closeQuietly(InputStream input) {
        try {
            input.close();
        } catch (Exception ignored) {
            // 客户端取消时连接可能已经关闭；资源清理必须幂等。
        }
    }
}
