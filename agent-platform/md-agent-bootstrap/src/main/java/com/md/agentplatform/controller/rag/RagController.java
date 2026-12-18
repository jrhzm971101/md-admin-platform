package com.md.agentplatform.controller.rag;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.chat.response.ChatStreamEvent;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.model.rag.request.RagAnswerRequest;
import com.md.agentplatform.model.rag.request.RagImportRequest;
import com.md.agentplatform.model.rag.request.RagSearchRequest;
import com.md.agentplatform.model.rag.request.RagWikiSyncRequest;
import com.md.agentplatform.model.rag.response.RagAnswerResponse;
import com.md.agentplatform.model.rag.response.RagDocumentView;
import com.md.agentplatform.model.rag.response.RagChunkView;
import com.md.agentplatform.model.rag.response.RagModuleStatsView;
import com.md.agentplatform.model.rag.response.RagSearchHit;
import com.md.agentplatform.model.rag.response.RagResourceView;
import com.md.agentplatform.model.rag.response.RagIngestionTaskView;
import com.md.agentplatform.model.rag.response.WikiSyncStatusView;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.server.service.IntelligentRetrievalService;
import com.md.agentplatform.server.rag.RagResourceService;
import com.md.agentplatform.server.service.RagIngestionTaskService;
import com.md.agentplatform.server.service.RagKnowledgeAdminService;
import com.md.agentplatform.server.service.RagAnswerService;
import com.md.agentplatform.server.service.WikiSyncService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.core.io.buffer.DataBufferUtils;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

/**
 * RAG 知识库页面接口。
 *
 * <ul>
 *   <li>GET    /api/rag/stats</li>
 *   <li>GET    /api/rag/documents</li>
 *   <li>GET    /api/rag/documents/{documentId}</li>
 *   <li>POST   /api/rag/documents/upload</li>
 *   <li>POST   /api/rag/documents/import</li>
 *   <li>DELETE /api/rag/documents/{documentId}</li>
 *   <li>POST   /api/rag/search</li>
 *   <li>POST   /api/rag/answer</li>
 *   <li>GET    /api/rag/wiki/status</li>
 *   <li>POST   /api/rag/wiki/sync</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/rag")
public class RagController {

    private final RagKnowledgeAdminService documents;
    private final RagIngestionTaskService ingestionTasks;
    private final IntelligentRetrievalService retrieval;
    private final RagAnswerService answers;
    private final WikiSyncService wikiSync;
    private final DataRoleAccessService authorization;
    private final RagResourceService resources;
    private final ObjectMapper objectMapper;
    private final long heartbeatMs;

    public RagController(
            RagKnowledgeAdminService documents,
            RagIngestionTaskService ingestionTasks,
            IntelligentRetrievalService retrieval,
            RagAnswerService answers,
            WikiSyncService wikiSync,
            DataRoleAccessService authorization,
            RagResourceService resources,
            ObjectMapper objectMapper,
            @Value("${agent-platform.chat-heartbeat-ms:15000}") long heartbeatMs) {
        this.documents = documents;
        this.ingestionTasks = ingestionTasks;
        this.retrieval = retrieval;
        this.answers = answers;
        this.wikiSync = wikiSync;
        this.authorization = authorization;
        this.resources = resources;
        this.objectMapper = objectMapper;
        this.heartbeatMs = Math.max(1_000L, heartbeatMs);
    }

    @GetMapping("/stats")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<RagModuleStatsView> stats() {
        return blocking(documents::stats);
    }

    @GetMapping("/documents")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<PageResult<RagDocumentView>> documents(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String docType,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return blocking(() -> documents.listDocuments(
                keyword, docType, page, size));
    }

    @GetMapping("/documents/{documentId}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<RagDocumentView> document(@PathVariable String documentId) {
        return blocking(() -> documents.document(documentId));
    }

    @GetMapping("/documents/{documentId}/chunks")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<List<RagChunkView>> chunks(@PathVariable String documentId) {
        return blocking(() -> documents.chunks(documentId));
    }

    @PostMapping(value = "/documents/upload",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<ResponseEntity<RagIngestionTaskView>> upload(
            @AuthenticationPrincipal Jwt jwt,
            @RequestPart("file") FilePart file) {
        String userId = userId(jwt);
        String ownerName = ownerName(jwt);
        String fileName = file.filename();
        Path temp;
        try {
            String suffix = fileName != null && fileName.contains(".")
                    ? fileName.substring(fileName.lastIndexOf('.'))
                    : ".tmp";
            temp = Files.createTempFile("rag-upload-", suffix);
        } catch (Exception e) {
            return Mono.error(e);
        }
        return DataBufferUtils.write(file.content(), temp)
                .then(blocking(() ->
                        ingestionTasks.enqueueUpload(temp, fileName, userId, ownerName)))
                .map(task -> ResponseEntity.accepted().body(task))
                .doFinally(signal -> {
                    try {
                        Files.deleteIfExists(temp);
                    } catch (Exception ignored) {
                    }
                });
    }

    @PostMapping("/documents/import")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<ResponseEntity<RagIngestionTaskView>> importDocument(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody RagImportRequest request) {
        return blocking(() -> ingestionTasks.enqueueLocation(
                request.location(), userId(jwt), ownerName(jwt)))
                .map(task -> ResponseEntity.accepted().body(task));
    }

    @GetMapping("/ingestion-tasks")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<PageResult<RagIngestionTaskView>> ingestionTasks(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return blocking(() -> ingestionTasks.list(
                userId(jwt), authorization.isSuperAdmin(jwt), page, size));
    }

    @GetMapping("/ingestion-tasks/{taskId}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<RagIngestionTaskView> ingestionTask(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String taskId) {
        return blocking(() -> ingestionTasks.get(
                taskId, userId(jwt), authorization.isSuperAdmin(jwt)));
    }

    @DeleteMapping("/documents/{documentId}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<ResponseEntity<?>> deleteDocument(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String documentId) {
        return blocking(() -> {
            documents.deleteDocument(
                    documentId, userId(jwt), authorization.isPrivileged(jwt));
            return ResponseEntity.ok(java.util.Map.of(
                    "deleted", documentId,
                    "message", "文档索引已删除"));
        });
    }

    @PostMapping("/search")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<List<RagSearchHit>> search(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody RagSearchRequest request) {
        if (request == null || request.query() == null || request.query().isBlank()) {
            return Mono.error(new IllegalArgumentException("query 不能为空"));
        }
        return blocking(() -> retrieval.search(
                request.query(),
                userId(jwt),
                request.limit() == null ? 10 : request.limit()));
    }

    /**
     * 知识问答统一入口：检索、引用和答案一次返回。
     *
     * <p>请求中的 {@code mode} 决定生成侧使用基础模型还是 Agent；
     * 用户身份只从 JWT 获取，请求体无法覆盖，检索权限与页面文档管理完全一致。
     */
    @PostMapping("/answer")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<RagAnswerResponse> answer(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody RagAnswerRequest request) {
        return blocking(() -> answers.answer(request, userId(jwt)));
    }

    /**
     * 页面使用的流式 RAG 问答。
     *
     * <p>该端点只作为 HTTP/SSE 适配层：检索、资源签名、模型/Agent 流和最终落库都在
     * {@link RagAnswerService#stream}。事件顺序为 run → resource* → delta* → result → done；
     * 失败时发 error → done，页面无需根据连接断开猜测是否成功。
     */
    @PostMapping(value = "/answer/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<ResponseEntity<?>> answerStream(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody RagAnswerRequest request) {
        String userId;
        try {
            userId = userId(jwt);
        } catch (RuntimeException error) {
            return Mono.just(errorResponse(HttpStatus.UNAUTHORIZED, error.getMessage()));
        }
        Flux<ChatStreamEvent> frames = Flux.defer(() -> answers.stream(request, userId))
                .onErrorResume(error -> Flux.just(
                        ChatStreamEvent.error(
                                error.getMessage() == null ? "RAG 流式问答失败" : error.getMessage()),
                        ChatStreamEvent.done(ChatStreamEvent.STATUS_ERROR, 0)));
        return Mono.just(ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(withHeartbeat(frames)));
    }

    /** 历史会话里的短期签名过期后，按稳定资源 ID 换取新的 TOS 预览地址。 */
    @GetMapping("/resources/{resourceId}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<RagResourceView> resource(@PathVariable String resourceId) {
        return blocking(() -> resources.resolve(resourceId));
    }

    @GetMapping("/wiki/status")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<WikiSyncStatusView> wikiStatus() {
        /*
         * WebFlux 下 @PreAuthorize 的响应式方法拦截器要求返回 Publisher。
         * 直接返回对象虽然能通过编译，但每个已认证请求都会在安全拦截器里报
         * “must return an instance of Publisher”，表现为稳定的 500。
         */
        return Mono.fromSupplier(wikiSync::status)
                .subscribeOn(Schedulers.boundedElastic());
    }

    @PostMapping("/wiki/sync")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<WikiSyncStatusView> syncWiki(
            @RequestBody(required = false) RagWikiSyncRequest request) {
        return blocking(() -> wikiSync.trigger(
                request != null && Boolean.TRUE.equals(request.full())));
    }

    private String userId(Jwt jwt) {
        String userId = authorization.userId(jwt, null);
        if (userId == null || userId.isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "缺少可信用户身份");
        }
        return userId;
    }

    /** 展示名优先用 display_name，没有时退回 IAM 唯一的 preferred_username。 */
    private String ownerName(Jwt jwt) {
        String displayName = jwt == null ? null : jwt.getClaimAsString("display_name");
        if (displayName != null && !displayName.isBlank()) {
            return displayName.trim();
        }
        return authorization.actor(jwt, null);
    }

    private Flux<ServerSentEvent<String>> withHeartbeat(Flux<ChatStreamEvent> frames) {
        Flux<ServerSentEvent<String>> data = frames.map(this::toSse);
        Flux<ServerSentEvent<String>> heartbeats = Flux.interval(Duration.ofMillis(heartbeatMs))
                .map(tick -> ServerSentEvent.<String>builder().comment("keep-alive").build());
        return Flux.merge(data, heartbeats)
                .takeUntil(frame -> ChatStreamEvent.TYPE_DONE.equals(frame.event()));
    }

    private ServerSentEvent<String> toSse(ChatStreamEvent frame) {
        try {
            return ServerSentEvent.<String>builder()
                    .event(frame.type())
                    .data(objectMapper.writeValueAsString(frame))
                    .build();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("RAG 事件序列化失败 type=" + frame.type(), e);
        }
    }

    private static ResponseEntity<?> errorResponse(HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(java.util.Map.of("error", message));
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get)
                .subscribeOn(Schedulers.boundedElastic());
    }
}
