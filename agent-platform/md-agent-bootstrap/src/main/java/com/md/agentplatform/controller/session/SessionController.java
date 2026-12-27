package com.md.agentplatform.controller.session;

import com.md.agentplatform.server.session.AgentSessionAdminService;
import com.md.agentplatform.server.session.ChatSessionLifecycleService;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.model.session.response.AgentSessionViews;
import com.md.agentplatform.model.session.request.SessionTitleUpdateRequest;
import com.md.agentplatform.model.session.response.SessionTitleView;
import com.md.agentplatform.model.state.response.AgentStateViews;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.function.Supplier;
import java.util.Map;
import java.util.List;

/**
 * 会话视图接口 —— 与前端「会话记录」页（{@code /sessions}）一一对应。
 *
 * <ul>
 *   <li>GET /api/sessions?agentId=&amp;source=&amp;from=&amp;to=&amp;keyword=&amp;hasState=&amp;limit=&amp;offset=
 *       会话列表（筛选 + 分页）</li>
 *   <li>GET /api/sessions/detail?userId=&amp;sessionId=
 *       一条会话的执行时间线 + 记忆清单</li>
 * </ul>
 *
 * <h2>一、为什么 userId / sessionId 是查询参数而不是路径段</h2>
 * 与状态存储页同一个理由（见 {@code StateStoreController} 的类注释）：{@code sessionId}
 * 由各入口自己算，形态不受本项目控制（可能含冒号、斜杠、中文），
 * 而 {@code userId} <b>允许为空</b>（库里有 user_id 为 NULL 的会话）——
 * 路径段表达不了"这一段是空的"，查询参数可以。
 *
 * <h2>二、为什么这一页没有写接口</h2>
 * 会话不是一张表，而是 {@code md_agent_run} 按 (user_id, session_id) 的聚合结果。
 * 改一条会话等于改它底下的一批 run，而 run 是历史事实、只增不改。
 * 要清记忆请去「状态存储」页（删的是状态，不是链路）；要清链路请用执行链路页的"清空"。
 * 两件事分开，是这一页能保持只读的原因。
 *
 * <h2>三、为什么每个方法都 subscribeOn(boundedElastic)</h2> 
 * 本项目是 <b>WebFlux</b>（请求跑在 Netty 事件循环线程上），而下面全是阻塞的 JDBC
 * （MyBatis + HikariCP）。在事件循环线程上做阻塞查询会把整条事件循环卡住 ——
 * 表现是"查一次会话，所有接口一起变慢"。{@code boundedElastic} 就是为包装阻塞调用准备的。
 */
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    private final AgentSessionAdminService service;

    @Autowired(required = false)
    private ChatSessionLifecycleService lifecycle;

    @Autowired(required = false)
    private DataRoleAccessService access;

    public SessionController(AgentSessionAdminService service) {
        this.service = service;
    }

    /**
     * 会话列表，按最近活动倒序。
     *
     * <p>全部筛选参数都可选：不给就是"全部会话"。{@code from} / {@code to} 是
     * <b>epoch millis</b>（与 run 表的时间列同一个口径）—— 页面把日期选择器的结果转成毫秒再传，
     * 后端不再解析日期字符串，也就不会出现"时区按谁算"的争议。
     */
    @GetMapping
    public Mono<AgentSessionViews.SessionPage> list(
            @RequestParam(name = "agentId", required = false) String agentId,
            @RequestParam(name = "source", required = false) String source,
            @RequestParam(name = "from", required = false) Long from,
            @RequestParam(name = "to", required = false) Long to,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "hasState", required = false) Boolean hasState,
            @RequestParam(name = "hasSnapshot", required = false) Boolean hasSnapshot,
            @RequestParam(name = "includeArchived", defaultValue = "false") boolean includeArchived,
            @RequestParam(name = "limit", defaultValue = "10") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) {
        return blocking(() -> includeArchived
                ? service.list(agentId, source, from, to, keyword, hasState, hasSnapshot,
                        true, limit, offset)
                : service.list(agentId, source, from, to, keyword, hasState, hasSnapshot,
                        limit, offset));
    }

    /**
     * 一条会话的详情：执行时间线（每次 run 都能跳到链路详情）+ 记忆清单。
     *
     * <p>{@code userId} 可以不传：库里确实存在 user_id 为 NULL 的会话
     * （老数据、非渠道入口），用空值查询走的是 NULL 安全等值，能查得到。
     */
    @GetMapping("/detail")
    public Mono<AgentSessionViews.SessionDetail> detail(
            @RequestParam(name = "userId", required = false) String userId,
            @RequestParam(name = "sessionId") String sessionId) {
        return blocking(() -> service.detail(userId, sessionId));
    }

    /** 左栏右键重命名。人工标题优先级高于异步 LLM 自动名称。 */
    @PutMapping("/title")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<SessionTitleView> rename(@RequestBody SessionTitleUpdateRequest request) {
        if (request == null || request.sessionId() == null || request.sessionId().isBlank()) {
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "sessionId 不能为空"));
        }
        if (request.title() == null || request.title().isBlank()) {
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "会话名称不能为空"));
        }
        return blocking(() -> new SessionTitleView(service.renameSession(
                request.userId(), request.sessionId(), request.title())));
    }

    /** 管理端批量修复无意义标题；只处理 AUTO 标题，人工标题不会覆盖。 */
    @PostMapping("/titles/regenerate")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<Map<String, Object>> regenerateTitles() {
        return blocking(service::regenerateMeaninglessTitles);
    }

    /** 归档当前用户的会话：只从列表隐藏，不删除 run、记忆或消息。 */
    @PostMapping("/archive")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<AgentSessionViews.LifecycleView> archive(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam("sessionId") String sessionId) {
        return blocking(() -> {
            requireLifecycle();
            requireSessionAccess(jwt, userId);
            return lifecycle.archive(userId, sessionId, actor(jwt));
        });
    }

    @PostMapping("/unarchive")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<AgentSessionViews.LifecycleView> unarchive(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam("sessionId") String sessionId) {
        return blocking(() -> {
            requireLifecycle();
            requireSessionAccess(jwt, userId);
            return lifecycle.unarchive(userId, sessionId);
        });
    }

    /** 硬删除会话及其 run、Trace、归档消息、附件、Artifact、状态槽位。 */
    @DeleteMapping
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<AgentSessionViews.DeleteResult> delete(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam("sessionId") String sessionId) {
        return blocking(() -> {
            requireLifecycle();
            requireSessionAccess(jwt, userId);
            return lifecycle.delete(userId, sessionId);
        });
    }

    @GetMapping("/lifecycle")
    public Mono<AgentSessionViews.LifecycleView> lifecycle(
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam("sessionId") String sessionId) {
        return blocking(() -> {
            requireLifecycle();
            return lifecycle.status(userId, sessionId);
        });
    }

    /**
     * 对话页历史回放：读取追加式归档，而不是可被 Compaction 改写的 AgentState.context。
     * 旧会话归档为空时由前端回落旧的 state messages 接口。
     */
    @GetMapping("/messages")
    public Mono<List<AgentStateViews.Message>> messages(
            @RequestParam("agentId") String agentId,
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam("sessionId") String sessionId,
            @RequestParam(value = "limit", defaultValue = "40") int limit,
            @RequestParam(value = "beforeMessageId", required = false) String beforeMessageId) {
        return blocking(() -> service.archivedMessages(
                agentId, userId, sessionId, limit, beforeMessageId));
    }

    /**
     * 把阻塞调用挪到弹性线程池。
     *
     * <p>{@code fromCallable} 的另一个好处：服务层抛的异常会变成 {@code onError}
     * 而不是直接冒到事件循环上，异常从响应式管道里出来时 {@code @ExceptionHandler} 依然生效。
     */
    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }

    private void requireLifecycle() {
        if (lifecycle == null) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "会话生命周期服务尚未初始化");
        }
    }

    private void requireSessionAccess(Jwt jwt, String userId) {
        if (access == null || access.isPrivileged(jwt)) {
            return;
        }
        String actor = access.actor(jwt, null);
        String subject = access.userId(jwt, null);
        if (userId == null || (!userId.equals(actor) && !userId.equals(subject))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只能管理自己的会话");
        }
    }

    private String actor(Jwt jwt) {
        return access == null ? "console" : access.actor(jwt, "console");
    }
}
