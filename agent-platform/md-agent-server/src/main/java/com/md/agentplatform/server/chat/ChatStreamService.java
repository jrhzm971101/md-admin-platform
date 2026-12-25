package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.response.ChatStreamEvent;
import com.md.agentplatform.model.chat.response.ChatArtifactView;
import com.md.agentplatform.model.chat.response.ToolApprovalDecisionResult;
import com.md.agentplatform.model.chat.response.ToolApprovalDecisionView;
import com.md.agentplatform.model.chat.response.ToolApprovalView;
import com.md.agentplatform.model.chat.model.ApprovalMode;
import com.md.agentplatform.model.chat.request.ChatContentPart;
import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;

import com.md.agentplatform.server.agent.AgentManager;
import com.md.agentplatform.server.agent.middleware.AgentRunTraceMiddleware;
import com.md.agentplatform.server.artifact.ArtifactService;
import com.md.agentplatform.server.artifact.ArtifactToolContext;
import com.md.agentplatform.server.common.UserFacingErrors;
import com.md.agentplatform.server.runtime.AgentRunExecutionStore;
import com.md.agentplatform.server.session.ChatSessionTitleService;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.server.trace.TraceRunIdGenerator;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.agent.ExecutionIdentity;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ConfirmResult;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionRule;
import io.agentscope.harness.agent.HarnessAgent;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 页面对话：把某个 agent 的一次调用变成一串 {@link ChatStreamEvent}。
 *
 * <p>为什么单独一层而不是直接写在控制器里：控制器是 HTTP 边界（bootstrap 模块），
 * 只该做协议适配（状态码、SSE 帧、心跳），而「哪些 AgentEvent 值得转成帧、怎么转」
 * 属于领域逻辑。官方 service 也是这个切法（web 层只翻译，dataplane 层产事件）。
 *
 * <p><b>与企微 / 飞书那条链路的区别</b>：那两条是「平台主动推消息」（renderer 自己
 * 管分片、节流、卡片更新），本类不管这些 —— 它只把事件转成帧，谁来消费是控制器的事。
 * 换句话说：本类是<b>只读观察者 + 翻译器</b>，不产生任何副作用，也不改 agent 的行为。
 *
 * <p><b>观测是白送的</b>：所有 agent 在装配时都无条件挂了运行链路 middleware
 * （见 ConfigurableAgentBuilder#applyTrace），所以从这里发起的每一次对话
 * 都会在执行链路页留下一条完整 run —— 本类不需要为此做任何事。
 */
@Component
public class ChatStreamService {

    private static final Logger log = LoggerFactory.getLogger(ChatStreamService.class);

    /**
     * 请求没带 userId 时的默认值。
     *
     * <p>userId 不能省：框架按 (userId, sessionId) 两维分区，它决定「这条对话和谁共享记忆」。
     * 本项目用的是 MySQL 状态存储（{@code MysqlAgentStateStore}），两者会拼成
     * {@code <userId>:<sessionId>} 存进 per-agent 状态表的 {@code session_id} 列
     * （已上线数据里能看到 {@code wo7U1Z...:sub-72aea1e9-...} 这种形态）；
     * 若换成 JSON 文件状态存储，userId 还会直接变成目录名
     * （{@code <root>/<agentId>/<userId>/<sessionId>/}），所以它同样是路径片段、必须消毒。
     * 给这个固定默认值的好处是：页面上的对话与企微 / 飞书来的对话在磁盘上天然分开，
     * 排查时一眼能认出「这条是控制台发起的」。
     */
    static final String CONSOLE_USER_ID = "console";

    /**
     * 路径片段长度上限。框架自己的上限是 255，这里收紧到 120：
     * 这两个值都可能落到文件名 / 目录名上（sessionId → {@code tasks/<sessionId>.json}；
     * 文件状态存储下 userId → 一级目录；MySQL 下两者拼成 {@code session_id} 列，
     * 框架对该列的上限是 255），留出余量，免得带上前缀后触到限制。
     */
    private static final int PATH_SEGMENT_MAX_LEN = 120;
    /**
     * 终端 run 的可回放帧在内存中保留一段时间；更长久的最终回答已经落在消息归档里。
     */
    private static final long DETACHED_RUN_RETENTION_MS = 2 * 60_000L;

    private final AgentManager agentManager;
    private final PendingConfirmationStore confirmationStore;
    private final AgentRunExecutionStore executionStore;
    private final ApprovalPolicyResolver approvalPolicyResolver;
    private final TaskExecutor resumeExecutor;
    private final Map<String, DetachedChatRun> detachedRuns = new ConcurrentHashMap<>();

    /**
     * 文件能力需要 TOS；本地关闭 Sandbox/TOS 时该 Bean 不存在，普通对话照常工作。
     * 用 required=false 保持既有服务层单测可以直接 new 出 ChatStreamService。
     */
    @Autowired(required = false)
    private ArtifactService artifactService;

    /** 首轮对话建立标题占位并投递异步 LLM 命名；不可用时不影响真实对话。 */
    @Autowired(required = false)
    private ChatSessionTitleService sessionTitles;

    /** 用户可见消息的追加式归档；与可压缩的 AgentState.context 分开。 */
    @Autowired(required = false)
    private ChatMessageArchiveService messageArchive;

    /**
     * 运行链路中间件：页面对话在发出 run 帧前先登记 trace，避免 HARNESS 沙箱初始化期间
     * 前端拿到 runId 后立即打开链路命中 404。required=false 保持服务层单测可 new。
     */
    @Autowired(required = false)
    private AgentRunTraceMiddleware runTraceMiddleware;

    /** 子 Agent 公开进度桥；测试直接 new 服务时可为空。 */
    @Autowired(required = false)
    private SubagentProgressBroker progressBroker;

    /** 测试便捷构造：确认缓存只在该服务实例内有效。 */
    public ChatStreamService(AgentManager agentManager) {
        this(agentManager, PendingConfirmationStore.inMemory(), null, null);
    }

    public ChatStreamService(AgentManager agentManager, PendingConfirmationStore confirmationStore) {
        this(agentManager, confirmationStore, null, null);
    }

    public ChatStreamService(
            AgentManager agentManager,
            PendingConfirmationStore confirmationStore,
            AgentRunExecutionStore executionStore) {
        this(agentManager, confirmationStore, executionStore, null, null);
    }

    public ChatStreamService(
            AgentManager agentManager,
            PendingConfirmationStore confirmationStore,
            AgentRunExecutionStore executionStore,
            ApprovalPolicyResolver approvalPolicyResolver) {
        this(agentManager, confirmationStore, executionStore, approvalPolicyResolver, null);
    }

    @Autowired
    public ChatStreamService(
            AgentManager agentManager,
            PendingConfirmationStore confirmationStore,
            AgentRunExecutionStore executionStore,
            ApprovalPolicyResolver approvalPolicyResolver,
            @Qualifier("agentExecutor") TaskExecutor resumeExecutor) {
        this.agentManager = agentManager;
        this.confirmationStore = confirmationStore;
        this.executionStore = executionStore;
        this.approvalPolicyResolver = approvalPolicyResolver;
        this.resumeExecutor = resumeExecutor;
    }

    /** agent 是否已装配。控制器要在开始写响应体之前用它决定 404。 */
    public boolean hasAgent(String agentId) {
        return agentId != null && !agentId.isBlank() && agentManager.exists(agentId);
    }

    /**
     * 一次对话。
     *
     * <p>整段包在 {@code Flux.defer} 里：帧的组装依赖订阅时才该产生的状态
     * （开始时刻、「有没有真的流过文本增量」）。写成 defer 之后，
     * 同一个返回的 Flux 被订阅两次也是两次独立调用，不会互相串味。
     *
     * @param agentId            已装配的 agent 名
     * @param message            用户这一轮说的话
     * @param requestedSessionId 请求方给的会话键；为空则现生成一个并回执在 run 帧里
     * @param requestedUserId    请求方给的用户标识；为空则用 {@link #CONSOLE_USER_ID}
     */
    public Flux<ChatStreamEvent> chat(String agentId, String message,
                                     String requestedSessionId, String requestedUserId) {
        return chatContent(
                agentId,
                List.of(TextBlock.builder().text(message).build()),
                List.of(),
                requestedSessionId,
                requestedUserId,
                false);
    }

    /** 多模态入口：文本、图片和文档已经转换为内容块。 */
    public Flux<ChatStreamEvent> chatContent(
            String agentId,
            List<ContentBlock> content,
            String requestedSessionId,
            String requestedUserId) {
        return chatContent(
                agentId, content, List.of(), requestedSessionId, requestedUserId, false);
    }

    /**
     * 页面聊天的后台执行入口：首帧仍通过 SSE 回传，但执行本身不依赖这个 HTTP 连接。
     * 切页、刷新或网络中断只会断开观察者，不会取消 Agent；显式停止仍走 cancel API。
     */
    public Flux<ChatStreamEvent> chatContentDetached(
            String agentId,
            List<ContentBlock> content,
            String requestedSessionId,
            String requestedUserId) {
        return chatContentDetached(
                agentId, content, List.of(), requestedSessionId, requestedUserId);
    }

    /**
     * 多模态后台执行入口；同时携带原始 parts 供用户消息归档保存附件元数据与 TOS 正文。
     */
    public Flux<ChatStreamEvent> chatContentDetached(
            String agentId,
            List<ContentBlock> content,
            List<ChatContentPart> archiveParts,
            String requestedSessionId,
            String requestedUserId) {
        return chatContent(
                agentId, content, archiveParts, requestedSessionId, requestedUserId, true);
    }

    /** 页面聊天的纯文本后台执行入口。 */
    public Flux<ChatStreamEvent> chatDetached(
            String agentId,
            String message,
            String requestedSessionId,
            String requestedUserId) {
        return chatContentDetached(
                agentId,
                List.of(TextBlock.builder().text(message).build()),
                List.of(),
                requestedSessionId,
                requestedUserId);
    }

    private Flux<ChatStreamEvent> chatContent(
            String agentId,
            List<ContentBlock> content,
            List<ChatContentPart> archiveParts,
            String requestedSessionId,
            String requestedUserId,
            boolean detached) {
        if (!hasAgent(agentId)) {
            // 控制器已经先判过一次，这里再判是为了守住「谁调用都必须给对 id」这个不变式，
            // 而不是靠调用方自觉。抛出去比返回空流好：空流会让页面显示一个空回答。
            throw new IllegalStateException("Agent 不存在: " + agentId);
        }

        String sessionId = resolveSessionId(requestedSessionId);
        String userId = resolveUserId(requestedUserId);
        if (content == null || content.isEmpty()) {
            throw new IllegalArgumentException("消息内容不能为空");
        }
        List<Msg> msgs = List.of(Msg.builder().role(MsgRole.USER).content(content).build());
        Flux<ChatStreamEvent> stream = detached
                ? executeDetached(agentId, msgs, sessionId, userId,
                        AgentTraceRun.SOURCE_CONSOLE, null, null, archiveParts)
                : execute(agentId, msgs, sessionId, userId, AgentTraceRun.SOURCE_CONSOLE,
                        null, false, null, archiveParts);
        ChatSessionTitleService titles = sessionTitles;
        if (titles == null) {
            return stream;
        }
        String firstMessage = msgs.get(0).getTextContent();
        return Mono.fromRunnable(() -> {
                    try {
                        titles.ensureAutoTitle(userId, sessionId, firstMessage);
                    } catch (RuntimeException error) {
                        log.warn("[Chat] 建立会话标题失败 session={} err={}",
                                sessionId, error.getClass().getSimpleName());
                    }
                })
                .subscribeOn(Schedulers.boundedElastic())
                .thenMany(stream);
    }

    /**
     * 评测专用执行入口。
     *
     * <p>复用与页面对话完全相同的流式事件组装，但使用独立来源标记和调用方指定的
     * 隔离会话。评测器只需要消费返回值收集答案与工具信息，不再通过 HTTP/SSE 绕行。
     */
    public Flux<ChatStreamEvent> evaluate(String agentId, String message,
                                          String sessionId, String userId) {
        if (!hasAgent(agentId)) {
            throw new IllegalStateException("Agent 不存在: " + agentId);
        }
        String resolvedSession = resolveSessionId(sessionId);
        String resolvedUser = resolveUserId(userId);
        List<Msg> msgs = List.of(Msg.builder().role(MsgRole.USER).textContent(message).build());
        return execute(agentId, msgs, resolvedSession, resolvedUser,
                AgentTraceRun.SOURCE_EVALUATION, null, false, null, List.of());
    }

    /**
     * 提交当前用户对一批工具调用的确认结果，并恢复同一会话。
     *
     * <p>工具参数不从请求体读取，而是从服务端的 {@link PendingConfirmationStore} 取回，
     * 前端只能决定 allow / deny，不能篡改待执行参数。
     */
    public Flux<ChatStreamEvent> confirm(
            String agentId,
            String confirmationId,
            String requestedSessionId,
            String requestedUserId,
            List<ToolConfirmationDecision> decisions) {
        if (!hasAgent(agentId)) {
            throw new IllegalStateException("Agent 不存在: " + agentId);
        }
        if (requestedSessionId == null || requestedSessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
        String sessionId = resolveSessionId(requestedSessionId);
        String userId = resolveUserId(requestedUserId);
        PendingConfirmation current = confirmationStore.get(confirmationId);
        validatePending(current, agentId, sessionId, userId);
        if (!current.approvalMode().allowsSelf()) {
            throw ApprovalAuthorizationException.adminRequired();
        }
        ResumePlan plan = prepareResume(
                current, decisions, true, userId);
        PendingConfirmation pending = confirmationStore.take(
                confirmationId,
                agentId,
                sessionId,
                userId,
                decisions,
                userId,
                null);
        return trackedResume(pending, plan);
    }

    /** 审批中心待办；只返回未过期、尚未消费且需要管理员处理的工单。 */
    public List<ToolApprovalView> pendingApprovals() {
        return confirmationStore.list().stream()
                .filter(pending -> pending.approvalMode().allowsAdmin())
                .map(this::toApprovalView)
                .toList();
    }

    /**
     * 当前登录用户的全局确认收件箱：包含父 Agent 和子 Agent 发起的待确认工单。
     * 前端全局壳轮询该列表，因此用户不在对话页时也能收到并处理确认。
     */
    public List<ToolApprovalView> pendingInboxForUser(String userId) {
        String owner = userId == null ? "" : userId.trim();
        if (owner.isEmpty()) {
            return List.of();
        }
        return confirmationStore.list().stream()
                .filter(pending -> owner.equals(pending.userId()))
                .map(this::toApprovalView)
                .toList();
    }

    /**
     * 全局确认弹窗提交当前用户的自助确认（SELF），由后台任务恢复目标 Agent。
     * 管理员工单（ADMIN）继续走审批中心的 {@link #submitApprovalDecision}。
     */
    public ToolApprovalDecisionResult submitSelfConfirmation(
            String confirmationId,
            List<ToolConfirmationDecision> decisions,
            String actor) {
        PendingConfirmation current = confirmationStore.get(confirmationId);
        String owner = actor == null ? "" : actor.trim();
        if (owner.isEmpty() || !current.userId().equals(owner)) {
            throw new IllegalArgumentException("确认请求不属于当前用户");
        }
        if (!current.approvalMode().allowsSelf()) {
            throw ApprovalAuthorizationException.adminRequired();
        }
        ResumePlan plan = prepareResume(current, decisions, true, owner);
        PendingConfirmation pending = confirmationStore.take(
                confirmationId,
                current.agentId(),
                current.sessionId(),
                owner,
                decisions,
                owner,
                null);
        dispatchResume(pending, plan);
        return new ToolApprovalDecisionResult(
                pending.confirmationId(),
                "ACCEPTED",
                pending.decision(),
                pending.resumeStatus(),
                "确认已提交，Agent 将在后台继续执行");
    }

    /**
     * 审批历史。默认返回最近 100 条，包含待审批、已批准、已拒绝和已过期工单。
     *
     * <p>列表只保留需要管理员审批的工单；申请人自助确认的请求仍在聊天链路中处理，
     * 不会混入管理员审批中心。
     */
    public List<ToolApprovalView> approvalHistory(int limit) {
        return confirmationStore.listHistory(
                        ApprovalMode.ADMIN, limit).stream()
                .map(this::toApprovalView)
                .toList();
    }

    /**
     * 审批中心处理一条确认，并以<b>原申请人</b>身份在后台恢复原会话。
     *
     * <p>这里不接受 agentId/sessionId/userId：三者全部从服务端 pending 快照取，
     * 避免审批请求把工具结果恢复到另一条会话里。审批人只决定 approved / denied。
     *
     * <p>该方法只负责校验、原子消费工单和提交后台任务，不等待 Agent 执行完成。
     * 所以审批页面的 HTTP 请求可以在几毫秒内结束，Agent 继续在后台运行。
     */
    public ToolApprovalDecisionResult submitApprovalDecision(
            String confirmationId,
            List<ToolConfirmationDecision> decisions,
            String approver,
            String decisionNote) {
        PendingConfirmation current = confirmationStore.get(confirmationId);
        if (!current.approvalMode().allowsAdmin()) {
            throw ApprovalAuthorizationException.selfApprovalOnly();
        }
        String actor = approver == null || approver.isBlank() ? "approver" : approver.trim();
        // 管理员同时就是原申请人时，允许使用“始终允许”；代他人审批时不修改申请人的规则。
        boolean allowApplyToolRule = current.userId().equals(actor);
        ResumePlan plan = prepareResume(
                current, decisions, allowApplyToolRule, actor);
        PendingConfirmation pending = confirmationStore.takeForApproval(
                confirmationId, decisions, actor, decisionNote);
        dispatchResume(pending, plan);
        return new ToolApprovalDecisionResult(
                pending.confirmationId(),
                "ACCEPTED",
                pending.decision(),
                pending.resumeStatus(),
                "审批已提交，Agent 将在后台继续执行");
    }

    private ResumePlan prepareResume(
            PendingConfirmation pending,
            List<ToolConfirmationDecision> decisions,
            boolean allowApplyToolRule,
            String actor) {
        Map<String, ToolConfirmationDecision> decisionMap = new LinkedHashMap<>();
        for (ToolConfirmationDecision decision : decisions == null ? List.<ToolConfirmationDecision>of() : decisions) {
            if (decision == null || decision.toolCallId() == null || decision.toolCallId().isBlank()) {
                throw new IllegalArgumentException("toolCallId 不能为空");
            }
            if (decisionMap.put(decision.toolCallId(), decision) != null) {
                throw new IllegalArgumentException("toolCallId 重复: " + decision.toolCallId());
            }
        }
        Set<String> expectedIds = new HashSet<>();
        for (ToolUseBlock toolCall : pending.toolCalls()) {
            expectedIds.add(toolCall.getId());
            if (!decisionMap.containsKey(toolCall.getId())) {
                throw new IllegalArgumentException("缺少工具调用决定: " + toolCall.getId());
            }
        }
        if (!expectedIds.containsAll(decisionMap.keySet())) {
            throw new IllegalArgumentException("提交了不属于当前确认请求的 toolCallId");
        }

        List<ConfirmResult> results = pending.toolCalls().stream()
                .map(toolCall -> {
                    ToolConfirmationDecision decision = decisionMap.get(toolCall.getId());
                    List<PermissionRule> rules = allowApplyToolRule && decision.approved()
                            && Boolean.TRUE.equals(decision.applyToolRule())
                            ? List.of(new PermissionRule(
                                    toolCall.getName(),
                                    null,
                                    PermissionBehavior.ALLOW,
                                    "user-confirmed"))
                            : List.of();
                    return new ConfirmResult(
                            decision.approved(),
                            toolCall,
                            rules,
                            decision.approved()
                                    ? "approved by " + actor
                                    : "denied by " + actor);
                })
                .toList();
        return new ResumePlan(results, pending.replyId());
    }

    private Flux<ChatStreamEvent> resumeFrames(
            PendingConfirmation pending,
            ResumePlan plan,
            Consumer<ChatStreamEvent> observer) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(Msg.METADATA_CONFIRM_RESULTS, plan.confirmResults());
        metadata.put(Msg.METADATA_CONFIRM_REQUEST_REPLY_ID, plan.replyId());
        Msg resume = Msg.builder()
                .role(MsgRole.USER)
                .textContent("用户已处理待确认的工具调用。")
                .metadata(metadata)
                .build();
        boolean subagentTarget = pending.hasSubagentTarget();
        String resumeAgent = subagentTarget ? pending.targetAgentName() : pending.agentId();
        String resumeSession = subagentTarget ? pending.targetSessionId() : pending.sessionId();
        return executeDetached(
                resumeAgent,
                List.of(resume),
                resumeSession,
                pending.userId(),
                subagentTarget ? "subagent" : AgentTraceRun.SOURCE_CONSOLE,
                pending.turnId(),
                observer,
                List.of());
    }

    /**
     * 前台确认仍把恢复内容流回当前聊天窗口，同时把恢复生命周期写回工单。
     */
    private Flux<ChatStreamEvent> trackedResume(
            PendingConfirmation pending,
            ResumePlan plan) {
        return Flux.defer(() -> {
            markResumeRunning(pending.confirmationId());
            AtomicBoolean finalized = new AtomicBoolean(false);
            AtomicReference<String> doneStatus = new AtomicReference<>();
            AtomicReference<String> errorMessage = new AtomicReference<>();
            return resumeFrames(pending, plan, event -> {
                if (ChatStreamEvent.TYPE_ERROR.equals(event.type())) {
                    Object message = event.data().get("message");
                    errorMessage.set(message == null ? "Agent 恢复执行失败" : String.valueOf(message));
                } else if (ChatStreamEvent.TYPE_DONE.equals(event.type())) {
                    Object status = event.data().get("status");
                    doneStatus.set(status == null ? ChatStreamEvent.STATUS_DONE : String.valueOf(status));
                    finalizeResume(
                            pending.confirmationId(), finalized,
                            doneStatus.get(), errorMessage.get());
                }
            });
        });
    }

    private void dispatchResume(PendingConfirmation pending, ResumePlan plan) {
        Runnable task = () -> trackedResume(pending, plan)
                .subscribe(
                        event -> {
                            // 后台执行不需要把回复推给审批页面；会话状态与链路仍由 Agent 自己持久化。
                        },
                        error -> {
                            markResumeFailed(pending.confirmationId(), errorSummary(error));
                            log.error("[Approval] 后台恢复异常 confirmation={} agent={}",
                                    pending.confirmationId(), pending.agentId(), error);
                        });
        try {
            if (resumeExecutor == null) {
                Schedulers.boundedElastic().schedule(task);
            } else {
                resumeExecutor.execute(task);
            }
        } catch (RuntimeException error) {
            markResumeFailed(pending.confirmationId(), errorSummary(error));
            throw new ApprovalResumeDispatchException(
                    "审批已保存，但后台恢复任务暂时无法启动，请稍后重试", error);
        }
    }

    private void finalizeResume(
            String confirmationId,
            AtomicBoolean finalized,
            String doneStatus,
            String errorMessage) {
        if (!finalized.compareAndSet(false, true)) {
            return;
        }
        if (ChatStreamEvent.STATUS_DONE.equals(doneStatus)) {
            markResumeCompleted(confirmationId, PendingConfirmation.RESUME_COMPLETED);
        } else if (ChatStreamEvent.STATUS_WAITING.equals(doneStatus)) {
            markResumeCompleted(confirmationId, PendingConfirmation.RESUME_WAITING_APPROVAL);
        } else if (ChatStreamEvent.STATUS_CANCELLED.equals(doneStatus)) {
            markResumeCompleted(confirmationId, PendingConfirmation.RESUME_CANCELLED);
        } else {
            markResumeFailed(
                    confirmationId,
                    errorMessage == null || errorMessage.isBlank()
                            ? "Agent 恢复执行失败" : errorMessage);
        }
    }

    private void markResumeRunning(String confirmationId) {
        try {
            confirmationStore.markResumeRunning(confirmationId);
        } catch (Exception error) {
            log.warn("[Approval] 更新恢复状态 RUNNING 失败 confirmation={} err={}",
                    confirmationId, errorSummary(error));
        }
    }

    private void markResumeCompleted(String confirmationId, String resumeStatus) {
        try {
            confirmationStore.markResumeCompleted(confirmationId, resumeStatus);
        } catch (Exception error) {
            log.warn("[Approval] 更新恢复终态失败 confirmation={} status={} err={}",
                    confirmationId, resumeStatus, errorSummary(error));
        }
    }

    private void markResumeFailed(String confirmationId, String error) {
        try {
            confirmationStore.markResumeFailed(confirmationId, error);
        } catch (Exception updateError) {
            log.warn("[Approval] 更新恢复失败状态失败 confirmation={} err={}",
                    confirmationId, errorSummary(updateError));
        }
    }

    /**
     * 一轮真正结束后，把该 run 仍处于 PENDING 的确认工单标记为 EXPIRED。
     * 否则确认中心会长期留下已经不可能再恢复的死工单。
     */
    private void expirePendingConfirmations(String runId) {
        if (confirmationStore == null || runId == null || runId.isBlank()) {
            return;
        }
        try {
            int expired = confirmationStore.expirePendingForRun(runId);
            if (expired > 0) {
                log.info("[Chat] 已关闭本轮遗留确认工单 run={} count={}", runId, expired);
            }
        } catch (RuntimeException error) {
            log.warn("[Chat] 关闭遗留确认工单失败 run={} err={}", runId, error.toString());
        }
    }

    private ToolApprovalView toApprovalView(PendingConfirmation pending) {
        return new ToolApprovalView(
                pending.confirmationId(),
                pending.agentId(),
                pending.sessionId(),
                pending.userId(),
                pending.targetAgentName(),
                pending.targetSessionId(),
                pending.approvalMode(),
                pending.runId(),
                pending.replyId(),
                confirmationTools(pending.toolCalls()),
                pending.createdAtMs(),
                pending.expiresAtMs(),
                pending.status(),
                pending.decision(),
                approvalDecisionViews(pending),
                pending.consumedBy(),
                pending.consumedAtMs(),
                pending.decisionNote(),
                pending.consumeMode(),
                pending.resumeStatus(),
                pending.resumeError(),
                pending.resumeStartedAtMs(),
                pending.resumeCompletedAtMs());
    }

    private static List<ToolApprovalDecisionView> approvalDecisionViews(
            PendingConfirmation pending) {
        Map<String, ToolConfirmationDecision> byCall = new LinkedHashMap<>();
        for (ToolConfirmationDecision decision : pending.decisions()) {
            byCall.put(decision.toolCallId(), decision);
        }
        return pending.toolCalls().stream().map(tool -> {
            ToolConfirmationDecision decision = byCall.get(tool.getId());
            return new ToolApprovalDecisionView(
                    tool.getId(),
                    tool.getName(),
                    decision != null && decision.approved(),
                    decision != null && Boolean.TRUE.equals(decision.applyToolRule()));
        }).toList();
    }

    private static String errorSummary(Throwable error) {
        return UserFacingErrors.forAgentExecution(error);
    }

    private record ResumePlan(
            List<ConfirmResult> confirmResults,
            String replyId) {
    }

    private static void validatePending(
            PendingConfirmation pending,
            String agentId,
            String sessionId,
            String userId) {
        if (!pending.agentId().equals(agentId)
                || !pending.sessionId().equals(sessionId)
                || !pending.userId().equals(userId)) {
            throw new IllegalArgumentException("确认请求与当前 Agent、会话或用户不匹配");
        }
    }

    private Flux<ChatStreamEvent> execute(
            String agentId,
            List<Msg> msgs,
            String sessionId,
            String userId,
            String source) {
        return execute(agentId, msgs, sessionId, userId, source, null, false, null, List.of());
    }

    /**
     * @param inheritedTurnId 工具确认恢复时沿用原 Turn；新对话为 null，由首个 runId 派生
     */
    private Flux<ChatStreamEvent> execute(
            String agentId,
            List<Msg> msgs,
            String sessionId,
            String userId,
            String source,
            String inheritedTurnId) {
        return execute(agentId, msgs, sessionId, userId, source, inheritedTurnId,
                false, null, List.of());
    }

    /**
     * 页面会话的后台执行入口：执行和 SSE 订阅解耦，浏览器断流只停止当前观察者，
     * 不会取消已经启动的 Agent；显式取消仍通过 run 执行状态机完成。
     */
    private Flux<ChatStreamEvent> executeDetached(
            String agentId,
            List<Msg> msgs,
            String sessionId,
            String userId,
            String source,
            String inheritedTurnId,
            Consumer<ChatStreamEvent> observer,
            List<ChatContentPart> archiveParts) {
        return execute(agentId, msgs, sessionId, userId, source, inheritedTurnId,
                true, observer, archiveParts);
    }

    private Flux<ChatStreamEvent> execute(
            String agentId,
            List<Msg> msgs,
            String sessionId,
            String userId,
            String source,
            String inheritedTurnId,
            boolean detached,
            Consumer<ChatStreamEvent> observer,
            List<ChatContentPart> archiveParts) {
        return Flux.defer(() -> {
            long startedAt = System.currentTimeMillis();
            String runId = TraceRunIdGenerator.next();
            String turnId = inheritedTurnId == null || inheritedTurnId.isBlank()
                    ? "turn-" + runId : inheritedTurnId;
            RuntimeContext ctx = RuntimeContext.builder()
                    .sessionId(sessionId)
                    .userId(userId)
                    .put(AgentTraceRegistry.RUN_ID_ATTR, runId)
                    .put(AgentTraceRegistry.SOURCE_ATTR, source)
                    .build();
            ArtifactService artifacts = artifactService;
            ChatMessageArchiveService archive = messageArchive;
            if (artifacts != null) {
                ctx.put(ArtifactToolContext.class, new ArtifactToolContext(
                        agentId, agentId, userId, sessionId, turnId, runId));
                for (Msg message : msgs) {
                    if (message.getRole() == MsgRole.USER) {
                        artifacts.bindMessage(turnId, runId, message.getId(), "USER");
                    }
                }
            }
            if (archive != null
                    && AgentTraceRun.SOURCE_CONSOLE.equals(source)
                    && (inheritedTurnId == null || inheritedTurnId.isBlank())) {
                Msg firstUser = msgs.stream()
                        .filter(message -> message.getRole() == MsgRole.USER)
                        .findFirst()
                        .orElse(null);
                archive.beginTurn(
                        turnId,
                        agentId,
                        userId,
                        sessionId,
                        runId,
                        firstUser == null ? "" : firstUser.getTextContent(),
                        firstUser == null ? null : firstUser.getId(),
                        archiveParts == null ? List.of() : archiveParts);
            }
            if (runTraceMiddleware != null) {
                var agent = agentManager.get(agentId);
                if (agent != null) {
                    try {
                        runTraceMiddleware.startRunEarly(agent, ctx, msgs, runId, source);
                    } catch (RuntimeException e) {
                        // 观测是旁路能力：提前登记失败不能阻断对话。
                        log.warn("[Chat] 提前登记运行链路失败 run={} err={}", runId, e.toString());
                    }
                }
            }

            Set<String> emittedArtifacts = new HashSet<>();
            AtomicReference<String> status = new AtomicReference<>(ChatStreamEvent.STATUS_DONE);
            boolean harnessMode = agentManager.get(agentId) instanceof HarnessAgent;
            log.info("[Chat] 开始 run={} turn={} agent={} session={} user={} messages={}",
                    runId, turnId, agentId, sessionId, userId, msgs.size());

            Flux<ChatStreamEvent> progressFrames = progressBroker == null
                    ? Flux.empty()
                    : progressBroker.stream(runId).map(progress -> ChatStreamEvent.subagentProgress(
                            progress.agentId(),
                            progress.iteration(),
                            progress.phase(),
                            progress.tool(),
                            progress.summary(),
                            progress.state(),
                            progress.atMs()));
            Flux<ChatStreamEvent> toolActionFrames = progressBroker == null
                    ? Flux.empty()
                    : progressBroker.toolActions(runId).map(action -> ChatStreamEvent.toolAction(
                            action.callId(), action.name(), action.summary(),
                            action.phase(), action.state(), action.kind(), action.atMs()));
            Flux<ChatStreamEvent> agentFrames = agentManager.stream(agentId, msgs, ctx)
                    // 一个上游事件可能产出多帧（例如工具结束帧 + 本轮上传的产物帧），
                    // 不能用 handle：Reactor 的 fuseable handle 对同一个上游事件只允许 next 一次。
                    .concatMap(event -> {
                        List<ChatStreamEvent> out = new ArrayList<>(2);
                        // Harness 会把子 Agent 的事件原样转发进父事件流，并用非空 source 标识来源。
                        // 这些子 Agent 的正文/thinking/最终结果只属于执行链路，不能冒充父 Agent
                        // 的临时正文或 final 推给对话页面，否则页面会先打印一大段子 Agent 回答，
                        // 等父 Agent 真正 final 到达时又被替换掉（看起来就是“打印后收起”）。
                        boolean forwardedSubagent = isForwardedSubagentEvent(event);
                        if (event instanceof TextBlockDeltaEvent td) {
                            String delta = td.getDelta();
                            if (!forwardedSubagent && delta != null && !delta.isEmpty()) {
                                out.add(ChatStreamEvent.delta(delta));
                            }
                        } else if (event instanceof ThinkingBlockDeltaEvent td) {
                            if (!forwardedSubagent && td.getDelta() != null && !td.getDelta().isEmpty()) {
                                out.add(ChatStreamEvent.thinking(td.getDelta()));
                            }
                        } else if (event instanceof ToolCallStartEvent tc) {
                            // Harness 对话只展示少量里程碑动作，由进度桥按关键级别上报；
                            // 原始工具 start/end 仍进入执行链路，不再逐条污染聊天气泡。
                            if (!harnessMode && !forwardedSubagent) {
                                out.add(ChatStreamEvent.tool(tc.getToolCallId(), tc.getToolCallName(),
                                        ChatStreamEvent.TOOL_PHASE_START, null,
                                        toolKind(tc.getToolCallName())));
                            }
                        } else if (event instanceof ToolResultEndEvent te) {
                            if (!harnessMode && !forwardedSubagent) {
                                out.add(ChatStreamEvent.tool(
                                        te.getToolCallId(),
                                        te.getToolCallName(),
                                        ChatStreamEvent.TOOL_PHASE_END,
                                        te.getState() == null ? null : te.getState().name(),
                                        toolKind(te.getToolCallName())));
                            }
                            emitArtifacts(artifacts, runId, emittedArtifacts, out::add);
                        } else if (event instanceof RequireUserConfirmEvent confirm) {
                            /*
                             * 子 Agent 的确认事件会被 Harness 原样转发进父事件流。
                             * 但 /confirm 只能恢复主 Agent 的 (agentId, sessionId)，
                             * 无法把 ConfirmResult 送进子 Agent 自己的会话；如果把它
                             * 当成主 Agent 的等待确认，就会出现：
                             * 1) 弹出一个点了也无法恢复的确认框；
                             * 2) 主 Agent 其实还在继续跑，整轮状态却被永久锁在 WAITING；
                             * 3) 后续 AgentResultEvent 被 WAITING 分支过滤，最终回答丢失。
                             * 子 Agent 的确认限制仍由父 Agent 作为工具失败感知并写入最终结论。
                             */
                            if (forwardedSubagent) {
                                SubagentTarget target = resolveSubagentTarget(confirm);
                                if (target == null) {
                                    log.warn("[Chat] 无法识别子 Agent 确认目标，忽略 run={} source={}",
                                            runId, confirm.getSource());
                                    return Flux.empty();
                                }
                                ApprovalMode childMode = approvalPolicyResolver == null
                                        ? ApprovalMode.SELF
                                        : approvalPolicyResolver.resolve(
                                                target.agentId(), confirm.getToolCalls());
                                PendingConfirmation childPending = confirmationStore.create(
                                        agentId,
                                        sessionId,
                                        userId,
                                        childMode,
                                        turnId,
                                        runId,
                                        confirm.getReplyId(),
                                        confirm.getToolCalls(),
                                        target.agentId(),
                                        target.sessionId());
                                log.info("[Chat] 子 Agent 工具确认已入队 parentRun={} parentAgent={} "
                                                + "childAgent={} childSession={} confirmation={} approvalMode={}",
                                        runId, agentId, target.agentId(), target.sessionId(),
                                        childPending.confirmationId(), childPending.approvalMode());
                                /*
                                 * 子 Agent 是后台异步任务，父 run 不会因它暂停；因此不向父 SSE
                                 * 发 confirm 帧、也不把父 run 置为 WAITING。确认工单由全局确认
                                 * 收件箱弹窗展示，确认后直接恢复子 Agent 会话。
                                 */
                                return Flux.empty();
                            }
                            ApprovalMode approvalMode = approvalPolicyResolver == null
                                    ? ApprovalMode.SELF
                                    : approvalPolicyResolver.resolve(
                                            agentId, confirm.getToolCalls());
                            PendingConfirmation pending = confirmationStore.create(
                                    agentId,
                                    sessionId,
                                    userId,
                                    approvalMode,
                                    turnId,
                                    runId,
                                    confirm.getReplyId(),
                                    confirm.getToolCalls());
                            status.set(ChatStreamEvent.STATUS_WAITING);
                            if (archive != null) {
                                archive.markWaiting(turnId, runId);
                            }
                            out.add(ChatStreamEvent.confirm(
                                    pending.confirmationId(),
                                    pending.replyId(),
                                    confirmationTools(pending.toolCalls()),
                                    pending.expiresAtMs(),
                                    pending.approvalMode()));
                        } else if (event instanceof AgentResultEvent result) {
                            if (!forwardedSubagent && artifacts != null && result.getResult() != null) {
                                artifacts.bindMessage(
                                        turnId,
                                        runId,
                                        result.getResult().getId(),
                                        "ASSISTANT");
                            }
                            if (!forwardedSubagent) {
                                /*
                                 * AgentResultEvent 代表主 Agent 这一轮已经真正产出终态。
                                 * 即使此前收到过确认事件、状态一度是 WAITING，也不能据此
                                 * 丢弃最终回答：框架在“等待确认后又继续跑完”的场景下依然
                                 * 会发 AgentResultEvent，以结果为准收口才是唯一事实来源。
                                 */
                                status.set(ChatStreamEvent.STATUS_DONE);
                                expirePendingConfirmations(runId);
                            }
                            if (!forwardedSubagent && result.getResult() != null) {
                                String text = result.getResult().getTextContent();
                                if (text != null && !text.isEmpty()) {
                                    if (archive != null
                                            && AgentTraceRun.SOURCE_CONSOLE.equals(source)) {
                                        // 归档提交必须先于 final/done；失败时整轮进入 error，
                                        // 不能出现“页面显示成功、刷新后没有回答”的分叉。
                                        archive.completeTurn(
                                                turnId,
                                                agentId,
                                                userId,
                                                sessionId,
                                                runId,
                                                text,
                                                result.getResult().getId());
                                    }
                                    // OnAgent 的最终结果与中间 reasoning 文本语义不同：
                                    // 即使前面流过临时 delta，这里也明确切到 final，
                                    // 让前端只把最终结果作为正式结论展示。
                                    out.add(ChatStreamEvent.finalAnswer(text));
                                }
                            }
                        }
                        return Flux.fromIterable(out);
                    })
                    .onErrorResume(err -> {
                        if (executionCancelled(runId)) {
                            status.set(ChatStreamEvent.STATUS_CANCELLED);
                            expirePendingConfirmations(runId);
                            if (archive != null
                                    && AgentTraceRun.SOURCE_CONSOLE.equals(source)) {
                                archive.finishTurn(turnId, runId, "CANCELLED");
                            }
                            log.info("[Chat] 用户取消导致执行异常收口 run={} err={}",
                                    runId, err.getClass().getSimpleName());
                            return Flux.empty();
                        }
                        status.set(ChatStreamEvent.STATUS_ERROR);
                        expirePendingConfirmations(runId);
                        if (archive != null
                                && AgentTraceRun.SOURCE_CONSOLE.equals(source)) {
                            archive.finishTurn(turnId, runId, "FAILED");
                        }
                        String summary = UserFacingErrors.forAgentExecution(err);
                        log.error("[Chat] 失败 run={} agent={} session={} err={}",
                                runId, agentId, sessionId, summary, err);
                        return Flux.just(ChatStreamEvent.error(summary));
                    })
                    .concatWith(Flux.defer(() -> {
                        long elapsedMs = System.currentTimeMillis() - startedAt;
                        String finalStatus = finalStatus(runId, status.get());
                        reconcileExecutionTerminal(runId, finalStatus);
                        List<ChatStreamEvent> tail = new ArrayList<>();
                        emitArtifacts(artifacts, runId, emittedArtifacts, tail::add);
                        tail.add(ChatStreamEvent.done(finalStatus, elapsedMs));
                        log.info("[Chat] 结束 run={} turn={} agent={} session={} status={} elapsedMs={}",
                                runId, turnId, agentId, sessionId, finalStatus, elapsedMs);
                        return Flux.fromIterable(tail);
                    }))
                    .doFinally(signal -> {
                        if (progressBroker != null) {
                            progressBroker.complete(runId);
                        }
                    });
            /*
             * 主 Agent 流是唯一的完成信号。进度流是长期打开的辅助 hot stream，
             * 不能直接与主流程 merge 让 merge 等待它们自然结束；否则框架已经完成、
             * trace 也已 success 时，SSE 仍可能卡在运行中，执行状态也无法收口。
             */
            Flux<ChatStreamEvent> body = Flux.create(sink -> {
                Disposable progressSubscription = Flux.empty().subscribe();
                Disposable toolActionSubscription = Flux.empty().subscribe();
                if (progressBroker != null) {
                    progressSubscription = progressFrames.subscribe(sink::next, sink::error);
                    toolActionSubscription = toolActionFrames.subscribe(sink::next, sink::error);
                }
                Disposable agentSubscription = agentFrames.subscribe(
                        sink::next,
                        sink::error,
                        () -> {
                            if (progressBroker != null) {
                                progressBroker.complete(runId);
                            }
                            sink.complete();
                        });
                Disposable finalProgressSubscription = progressSubscription;
                Disposable finalToolSubscription = toolActionSubscription;
                sink.onDispose(() -> {
                    agentSubscription.dispose();
                    finalProgressSubscription.dispose();
                    finalToolSubscription.dispose();
                    if (progressBroker != null) {
                        progressBroker.complete(runId);
                    }
                });
            });

            Flux<ChatStreamEvent> sourceFrames = Flux.concat(
                    Flux.just(ChatStreamEvent.run(
                            agentId, sessionId, userId, runId, turnId, startedAt)),
                    body);
            if (!detached) {
                return observer == null ? sourceFrames : sourceFrames.doOnNext(observer);
            }
            return detachRun(runId, agentId, userId, sourceFrames, observer);
        });
    }

    /**
     * 重新订阅一个仍在内存中的后台 run。断线页面/网络重连可以拿回从头开始的帧；
     * 超过保留窗口或服务重启后返回 null，由调用方提示改走会话历史回放。
     */
    public Flux<ChatStreamEvent> attachRun(String agentId, String runId, String requester) {
        if (agentId == null || agentId.isBlank() || runId == null || runId.isBlank()) {
            return null;
        }
        DetachedChatRun run = detachedRuns.get(runId.trim());
        if (run == null || !agentId.equals(run.agentId)) {
            return null;
        }
        if (requester != null && !requester.isBlank() && !requester.equals(run.userId)) {
            return null;
        }
        return run.frames;
    }

    /**
     * 用 replay sink 把真实执行与 HTTP 观察者拆开。source 订阅由本服务持有，
     * 因此任意 SSE 客户端的 cancel/断开都不会传到 AgentRunCoordinator。
     */
    private Flux<ChatStreamEvent> detachRun(
            String runId,
            String agentId,
            String userId,
            Flux<ChatStreamEvent> sourceFrames,
            Consumer<ChatStreamEvent> observer) {
        Sinks.Many<ChatStreamEvent> sink = Sinks.many().replay().all();
        DetachedChatRun run = new DetachedChatRun(agentId, userId, sink.asFlux());
        DetachedChatRun previous = detachedRuns.put(runId, run);
        if (previous != null) {
            Disposable old = previous.subscription.get();
            if (old != null) {
                old.dispose();
            }
            log.warn("[Chat] 覆盖了重复 runId 的后台执行缓存 run={}", runId);
        }

        Disposable subscription = sourceFrames.subscribe(
                frame -> {
                    if (observer != null) {
                        try {
                            observer.accept(frame);
                        } catch (RuntimeException error) {
                            log.warn("[Chat] 后台执行观察者处理帧失败 run={} type={} err={}",
                                    runId, frame.type(), error.toString());
                        }
                    }
                    Sinks.EmitResult emitted = sink.tryEmitNext(frame);
                    if (emitted != Sinks.EmitResult.OK) {
                        log.warn("[Chat] 后台执行帧入队失败 run={} type={} result={}",
                                runId, frame.type(), emitted);
                    }
                },
                error -> {
                    sink.tryEmitError(error);
                    scheduleDetachedEviction(runId, run);
                },
                () -> {
                    sink.tryEmitComplete();
                    scheduleDetachedEviction(runId, run);
                });
        run.subscription.set(subscription);
        return run.frames;
    }

    private void scheduleDetachedEviction(String runId, DetachedChatRun run) {
        Schedulers.parallel().schedule(
                () -> detachedRuns.remove(runId, run),
                DETACHED_RUN_RETENTION_MS,
                TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    public void shutdownDetachedRuns() {
        for (DetachedChatRun run : detachedRuns.values()) {
            Disposable subscription = run.subscription.get();
            if (subscription != null) {
                subscription.dispose();
            }
        }
        detachedRuns.clear();
    }

    private static final class DetachedChatRun {
        private final String agentId;
        private final String userId;
        private final Flux<ChatStreamEvent> frames;
        private final AtomicReference<Disposable> subscription = new AtomicReference<>();

        private DetachedChatRun(
                String agentId,
                String userId,
                Flux<ChatStreamEvent> frames) {
            this.agentId = agentId;
            this.userId = userId;
            this.frames = frames;
        }
    }

    /**
     * 工具成功返回时登记已经提交为 READY。这里按数据库事实读取而不是解析模型可见文本，
     * 所以模型即使声称“已生成下载链接”，也不能让页面出现不存在的文件。
     */
    private static void emitArtifacts(
            ArtifactService artifacts,
            String runId,
            Set<String> emitted,
            java.util.function.Consumer<ChatStreamEvent> consumer) {
        if (artifacts == null) {
            return;
        }
        List<ChatArtifactView> ready;
        try {
            ready = artifacts.readyByRun(runId);
        } catch (RuntimeException error) {
            // 文件本身已经安全落库；通知查询失败只影响当前连接，历史查询仍能恢复。
            log.warn("[Chat] 读取本轮输出文件失败 run={} err={}",
                    runId, error.toString(), error);
            return;
        }
        // 下游消费（包括 SSE 序列化）的异常不能被吞掉，否则页面会静默丢失文件卡片。
        for (ChatArtifactView artifact : ready) {
            if (emitted.add(artifact.artifactId())) {
                consumer.accept(ChatStreamEvent.artifact(artifact));
            }
        }
    }

    /**
     * Harness 的子 Agent 调度在框架里就是普通工具，但主页面应把它识别为关键节点，
     * 只提示“开始/返回”，不能把工具结果正文直接渲染成答案。
     */
    /**
     * Harness 转发的子 Agent 事件会带非空 {@code source}
     * （格式 {@code parentSessionId/agentId/subagentSessionId}）；顶层事件为 null。
     */
    private static boolean isForwardedSubagentEvent(AgentEvent event) {
        return event != null && event.getSource() != null && !event.getSource().isBlank();
    }

    /**
     * 解析被转发事件所属的子 Agent 与会话。优先用框架给出的 ExecutionIdentity，
     * 老版本或缺失时回落解析 Harness 的 source 路径：{@code parentSession/agentId/childSession}。
     */
    private SubagentTarget resolveSubagentTarget(AgentEvent event) {
        ExecutionIdentity execution = event == null ? null : event.getExecution();
        if (execution != null
                && execution.agentId() != null && !execution.agentId().isBlank()
                && execution.sessionId() != null && execution.sessionId().startsWith("sub-")
                && hasAgent(execution.agentId())) {
            return new SubagentTarget(execution.agentId(), execution.sessionId());
        }
        String source = event == null ? null : event.getSource();
        if (source == null || source.isBlank()) {
            return null;
        }
        String[] parts = source.split("/");
        if (parts.length < 3) {
            return null;
        }
        String childAgent = parts[parts.length - 2] == null ? "" : parts[parts.length - 2].trim();
        String childSession = parts[parts.length - 1] == null ? "" : parts[parts.length - 1].trim();
        if (childAgent.isEmpty() || childSession.isEmpty()
                || "remote".equalsIgnoreCase(childAgent)
                || !childSession.startsWith("sub-")
                || !hasAgent(childAgent)) {
            return null;
        }
        return new SubagentTarget(childAgent, childSession);
    }

    private record SubagentTarget(String agentId, String sessionId) {
    }

    private static String toolKind(String toolName) {
        if ("agent_spawn".equals(toolName)
                || "wait_async_results".equals(toolName)
                || "task_output".equals(toolName)
                || "task_list".equals(toolName)) {
            return "subagent";
        }
        return null;
    }

    private String finalStatus(String runId, String current) {
        if (ChatStreamEvent.STATUS_WAITING.equals(current)) {
            return current;
        }
        return executionCancelled(runId) ? ChatStreamEvent.STATUS_CANCELLED : current;
    }

    private boolean executionCancelled(String runId) {
        if (executionStore == null) {
            return false;
        }
        AgentRunExecutionEntity execution;
        try {
            execution = executionStore.find(runId);
        } catch (Exception e) {
            log.warn("[Chat] 读取执行状态失败 run={} err={}", runId, e.getMessage());
            return false;
        }
        if (execution == null) {
            return false;
        }
        AgentRunExecutionStatus status = execution.statusAsEnum();
        return status == AgentRunExecutionStatus.CANCEL_REQUESTED
                || status == AgentRunExecutionStatus.CANCELLED;
    }

    /**
     * 正常路径由 AgentRunCoordinator 的 usingWhen 收口；发出 done 前再做一次幂等兜底，
     * 防止 trace 已经完成但执行表仍停在 RUNNING，导致会话永久处理中并挡住下一轮。
     */
    private void reconcileExecutionTerminal(String runId, String finalStatus) {
        if (executionStore == null || ChatStreamEvent.STATUS_WAITING.equals(finalStatus)) {
            return;
        }
        try {
            AgentRunExecutionEntity row = executionStore.find(runId);
            if (row == null || row.terminal()) {
                return;
            }
            long now = System.currentTimeMillis();
            String owner = row.getOwnerInstance();
            if (ChatStreamEvent.STATUS_CANCELLED.equals(finalStatus)) {
                executionStore.markCancelled(runId, owner, now, "对话流取消收口");
            } else if (ChatStreamEvent.STATUS_ERROR.equals(finalStatus)) {
                executionStore.markFailed(runId, owner, now, "CHAT_STREAM_ERROR", "对话流异常结束");
            } else {
                executionStore.markDone(runId, owner, now);
            }
        } catch (RuntimeException error) {
            log.warn("[Chat] 兜底收口执行状态失败 run={} status={} err={}",
                    runId, finalStatus, error.toString());
        }
    }

    private static List<Map<String, Object>> confirmationTools(List<ToolUseBlock> tools) {
        return tools.stream().map(tool -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("toolCallId", tool.getId());
            view.put("name", tool.getName());
            view.put("input", tool.getInput());
            view.put("state", tool.getState() == null ? null : tool.getState().name());
            return view;
        }).toList();
    }

    /**
     * 会话键：请求没带就现生成一个。
     *
     * <p><b>为什么必须过 {@link #sanitize}</b>：harness 把会话键直接当成任务文件名
     * （见下方 tasks 路径）。框架自己的校验只拦斜杠，冒号能过校验，
     * 但在 Windows 下会让 {@code Path.of} 抛 InvalidPathException ——
     * 表现是「harness 一进推理就崩」，且只有 harness 会中招。
     * 这条路在企微那条链路上已经踩过一次
     * （见 WeComThinkRenderer#resolveSessionId 的注释与 HarnessSessionIdTest），
     * 这里不重复踩。
     */
    static String resolveSessionId(String requested) {
        String raw = requested == null ? "" : requested.trim();
        if (raw.isEmpty() || isDotsOnly(sanitize(raw))) {
            // 短随机串而不是 UUID 全量：它会出现在磁盘路径上，短一点肉眼好看也够唯一。
            raw = "console-" + UUID.randomUUID().toString().substring(0, 8);
        }
        return clip(sanitize(raw));
    }

    /**
     * 用户标识：请求没带就用默认值。
     *
     * <p><b>它同样是路径片段，消毒标准不能松</b>：在文件状态存储下 userId 就是工作区里的一级目录，
     * 在 MySQL 状态存储下它与 sessionId 用 {@code :} 拼成同一列 ——
     * 不消毒的话，前者能让对话产物写到别的目录去，后者会让带 {@code :} 的值把
     * 「谁」和「哪个会话」的边界搅乱。
     *
     * <p>点号序列单独挡一道：{@code .} 与 {@code ..} 能通过字符集校验（点号是允许字符），
     * 但作为目录名会让路径解析跳到上一层 —— 那是唯一一条"洗完之后仍然危险"的值，
     * 直接回落到默认用户，不做静默改写（改写后 {@code ..} 会变成别的东西，更难排查）。
     */
    static String resolveUserId(String requested) {
        String raw = requested == null ? "" : requested.trim();
        if (raw.isEmpty()) {
            return CONSOLE_USER_ID;
        }
        String safe = sanitize(raw);
        if (isDotsOnly(safe)) {
            log.warn("[Chat] userId 是全点号序列，已回落到默认用户: raw={}", raw);
            return CONSOLE_USER_ID;
        }
        return clip(safe);
    }

    /**
     * 全点号（含空串）：作为目录名一律是"跳到上一层"或"空名字"，
     * 不能出现在路径片段的位置上。
     */
    private static boolean isDotsOnly(String value) {
        return value.isEmpty() || value.chars().allMatch(c -> c == '.');
    }

    /** 截到路径片段长度上限。 */
    private static String clip(String value) {
        return value.length() <= PATH_SEGMENT_MAX_LEN
                ? value
                : value.substring(0, PATH_SEGMENT_MAX_LEN);
    }

    /** 收敛成文件名安全字符集：点、下划线、连字符保留，其余一律替换成连字符。 */
    static String sanitize(String raw) {
        return raw.replaceAll("[^A-Za-z0-9._-]", "-");
    }
}
