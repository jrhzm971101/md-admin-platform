package com.md.agentplatform.controller.workspace;

import com.md.agentplatform.model.workspace.response.WorkspaceCodeReviewViews;
import com.md.agentplatform.model.workspace.response.WorkspaceRuntimeViews;
import com.md.agentplatform.server.workspace.CodeReviewService;
import com.md.agentplatform.server.workspace.WorkspaceRuntimeService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.function.Supplier;

/**
 * 工作区运行态文件的只读接口。
 *
 * <p>这里只有 GET。{@code MEMORY.md} 与 {@code memory/**} 由框架维护，
 * 页面可以查看某个用户、某个会话实际留下的内容，但不能保存、删除或回滚。
 */
@RestController
@RequestMapping("/api/workspace/runtime")
public class WorkspaceRuntimeController {

    private final WorkspaceRuntimeService service;
    private final CodeReviewService codeReviewService;

    public WorkspaceRuntimeController(WorkspaceRuntimeService service,
                                      CodeReviewService codeReviewService) {
        this.service = service;
        this.codeReviewService = codeReviewService;
    }

    @GetMapping("/sessions")
    public Mono<List<WorkspaceRuntimeViews.SessionRow>> sessions(
            @RequestParam("agentName") String agentName,
            @RequestParam("userId") String userId) {
        return blocking(() -> service.listSessions(agentName, userId));
    }

    @GetMapping("/files")
    public Mono<WorkspaceRuntimeViews.DirectoryView> files(
            @RequestParam("agentName") String agentName,
            @RequestParam("userId") String userId,
            @RequestParam("sessionId") String sessionId,
            @RequestParam(value = "path", required = false) String path) {
        return blocking(() -> service.list(agentName, userId, sessionId, path));
    }

    @GetMapping("/file")
    public Mono<WorkspaceRuntimeViews.FileView> file(
            @RequestParam("agentName") String agentName,
            @RequestParam("userId") String userId,
            @RequestParam("sessionId") String sessionId,
            @RequestParam("path") String path) {
        return blocking(() -> service.read(agentName, userId, sessionId, path));
    }

    /** 本轮 / 指定 run 的代码改动摘要，按仓库分组。 */
    @GetMapping("/changes")
    public Mono<WorkspaceCodeReviewViews.ChangesView> changes(
            @RequestParam("agentName") String agentName,
            @RequestParam("userId") String userId,
            @RequestParam("sessionId") String sessionId,
            @RequestParam(value = "runId", required = false) String runId) {
        return blocking(() -> codeReviewService.changes(agentName, userId, sessionId, runId));
    }

    /** 单文件对照：修改前 / 修改后内容与 unified patch。 */
    @GetMapping("/changes/file")
    public Mono<WorkspaceCodeReviewViews.FileDiffView> changesFile(
            @RequestParam("agentName") String agentName,
            @RequestParam("userId") String userId,
            @RequestParam("sessionId") String sessionId,
            @RequestParam(value = "runId", required = false) String runId,
            @RequestParam("repo") String repo,
            @RequestParam("path") String path) {
        return blocking(() -> codeReviewService.fileDiff(
                agentName, userId, sessionId, runId, repo, path));
    }

    /** 会话内已记录代码改动基线的 run 列表。 */
    @GetMapping("/changes/runs")
    public Mono<List<WorkspaceCodeReviewViews.RunBaseline>> changesRuns(
            @RequestParam("agentName") String agentName,
            @RequestParam("userId") String userId,
            @RequestParam("sessionId") String sessionId) {
        return blocking(() -> codeReviewService.listRuns(agentName, userId, sessionId));
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}
