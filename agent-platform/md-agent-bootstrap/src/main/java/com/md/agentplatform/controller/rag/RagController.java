package com.md.agentplatform.controller.rag;

import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.model.rag.RagIngestionResult;
import com.md.agentplatform.model.rag.request.RagAnswerRequest;
import com.md.agentplatform.model.rag.request.RagImportRequest;
import com.md.agentplatform.model.rag.request.RagSearchRequest;
import com.md.agentplatform.model.rag.request.RagWikiSyncRequest;
import com.md.agentplatform.model.rag.response.RagAnswerResponse;
import com.md.agentplatform.model.rag.response.RagDocumentView;
import com.md.agentplatform.model.rag.response.RagChunkView;
import com.md.agentplatform.model.rag.response.RagModuleStatsView;
import com.md.agentplatform.model.rag.response.RagSearchHit;
import com.md.agentplatform.model.rag.response.WikiSyncStatusView;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.server.service.IntelligentRetrievalService;
import com.md.agentplatform.server.service.RagIngestionService;
import com.md.agentplatform.server.service.RagKnowledgeAdminService;
import com.md.agentplatform.server.service.RagAnswerService;
import com.md.agentplatform.server.service.WikiSyncService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
import reactor.core.scheduler.Schedulers;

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
    private final RagIngestionService ingestion;
    private final IntelligentRetrievalService retrieval;
    private final RagAnswerService answers;
    private final WikiSyncService wikiSync;
    private final DataRoleAccessService authorization;

    public RagController(
            RagKnowledgeAdminService documents,
            RagIngestionService ingestion,
            IntelligentRetrievalService retrieval,
            RagAnswerService answers,
            WikiSyncService wikiSync,
            DataRoleAccessService authorization) {
        this.documents = documents;
        this.ingestion = ingestion;
        this.retrieval = retrieval;
        this.answers = answers;
        this.wikiSync = wikiSync;
        this.authorization = authorization;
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
    public Mono<ResponseEntity<RagIngestionResult>> upload(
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
                        ingestion.ingestPath(temp, fileName, userId, ownerName)))
                .map(result -> result.success()
                        ? ResponseEntity.ok(result)
                        : ResponseEntity.unprocessableEntity().body(result))
                .doFinally(signal -> {
                    try {
                        Files.deleteIfExists(temp);
                    } catch (Exception ignored) {
                    }
                });
    }

    @PostMapping("/documents/import")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<ResponseEntity<RagIngestionResult>> importDocument(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody RagImportRequest request) {
        return blocking(() -> ingestion.ingestLocation(
                request.location(), userId(jwt), ownerName(jwt)))
                .map(result -> result.success()
                        ? ResponseEntity.ok(result)
                        : ResponseEntity.unprocessableEntity().body(result));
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

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get)
                .subscribeOn(Schedulers.boundedElastic());
    }
}
