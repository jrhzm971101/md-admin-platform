package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.alert.request.Text;

import com.md.agentplatform.model.chat.response.ChatStreamEvent;
import com.md.agentplatform.model.chat.response.ToolApprovalView;
import com.md.agentplatform.model.chat.model.ApprovalMode;
import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;

import com.md.agentplatform.server.agent.AgentManager;
import com.md.agentplatform.server.runtime.AgentRunExecutionStore;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.server.trace.TraceRunIdGenerator;
import io.agentscope.core.agent.RuntimeContext;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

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

    private final AgentManager agentManager;
    private final PendingConfirmationStore confirmationStore;
    private final AgentRunExecutionStore executionStore;
    private final ApprovalPolicyResolver approvalPolicyResolver;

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
        this(agentManager, confirmationStore, executionStore, null);
    }

    @Autowired
    public ChatStreamService(
            AgentManager agentManager,
            PendingConfirmationStore confirmationStore,
            AgentRunExecutionStore executionStore,
            ApprovalPolicyResolver approvalPolicyResolver) {
        this.agentManager = agentManager;
        this.confirmationStore = confirmationStore;
        this.executionStore = executionStore;
        this.approvalPolicyResolver = approvalPolicyResolver;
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
                requestedSessionId,
                requestedUserId);
    }

    /** 多模态入口：文本、图片和文档已经转换为内容块。 */
    public Flux<ChatStreamEvent> chatContent(
            String agentId,
            List<ContentBlock> content,
            String requestedSessionId,
            String requestedUserId) {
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
        return execute(agentId, msgs, sessionId, userId, AgentTraceRun.SOURCE_CONSOLE);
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
                AgentTraceRun.SOURCE_EVALUATION);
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
        PendingConfirmation pending = confirmationStore.take(
                confirmationId, agentId, sessionId, userId);
        return resume(pending, decisions, true, "current user");
    }

    /** 审批中心列表；只返回未过期、尚未消费的确认请求。 */
    public List<ToolApprovalView> pendingApprovals() {
        return confirmationStore.list().stream()
                .filter(pending -> pending.approvalMode().allowsAdmin())
                .map(pending -> new ToolApprovalView(
                        pending.confirmationId(),
                        pending.agentId(),
                        pending.sessionId(),
                        pending.userId(),
                        pending.approvalMode(),
                        pending.runId(),
                        pending.replyId(),
                        confirmationTools(pending.toolCalls()),
                        pending.createdAtMs(),
                        pending.expiresAtMs()))
                .toList();
    }

    /**
     * 审批中心处理一条确认，并以<b>原申请人</b>身份恢复原会话。
     *
     * <p>这里不接受 agentId/sessionId/userId：三者全部从服务端 pending 快照取，
     * 避免审批请求把工具结果恢复到另一条会话里。审批人只决定 approved / denied。
     */
    public Flux<ChatStreamEvent> decideApproval(
            String confirmationId,
            List<ToolConfirmationDecision> decisions,
            String approver) {
        PendingConfirmation current = confirmationStore.get(confirmationId);
        if (!current.approvalMode().allowsAdmin()) {
            throw ApprovalAuthorizationException.selfApprovalOnly();
        }
        PendingConfirmation pending = confirmationStore.takeForApproval(confirmationId);
        String actor = approver == null || approver.isBlank() ? "approver" : approver.trim();
        return resume(pending, decisions, false, actor);
    }

    private Flux<ChatStreamEvent> resume(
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
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(Msg.METADATA_CONFIRM_RESULTS, results);
        metadata.put(Msg.METADATA_CONFIRM_REQUEST_REPLY_ID, pending.replyId());
        Msg resume = Msg.builder()
                .role(MsgRole.USER)
                .textContent("用户已处理待确认的工具调用。")
                .metadata(metadata)
                .build();
        return execute(
                pending.agentId(),
                List.of(resume),
                pending.sessionId(),
                pending.userId(),
                AgentTraceRun.SOURCE_CONSOLE);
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
        return Flux.defer(() -> {
            long startedAt = System.currentTimeMillis();
            String runId = TraceRunIdGenerator.next();
            RuntimeContext ctx = RuntimeContext.builder()
                    .sessionId(sessionId)
                    .userId(userId)
                    .put(AgentTraceRegistry.RUN_ID_ATTR, runId)
                    .put(AgentTraceRegistry.SOURCE_ATTR, source)
                    .build();

            AtomicBoolean streamedText = new AtomicBoolean(false);
            AtomicReference<String> status = new AtomicReference<>(ChatStreamEvent.STATUS_DONE);
            log.info("[Chat] 开始 run={} agent={} session={} user={} messages={}",
                    runId, agentId, sessionId, userId, msgs.size());

            Flux<ChatStreamEvent> body = agentManager.stream(agentId, msgs, ctx)
                    .<ChatStreamEvent>handle((event, sink) -> {
                        if (event instanceof TextBlockDeltaEvent td) {
                            String delta = td.getDelta();
                            if (delta != null && !delta.isEmpty()) {
                                streamedText.set(true);
                                sink.next(ChatStreamEvent.delta(delta));
                            }
                            return;
                        }
                        if (event instanceof ThinkingBlockDeltaEvent td) {
                            if (td.getDelta() != null && !td.getDelta().isEmpty()) {
                                sink.next(ChatStreamEvent.thinking(td.getDelta()));
                            }
                            return;
                        }
                        if (event instanceof ToolCallStartEvent tc) {
                            sink.next(ChatStreamEvent.tool(tc.getToolCallId(), tc.getToolCallName(),
                                    ChatStreamEvent.TOOL_PHASE_START));
                            return;
                        }
                        if (event instanceof ToolResultEndEvent te) {
                            sink.next(ChatStreamEvent.tool(te.getToolCallId(), te.getToolCallName(),
                                    ChatStreamEvent.TOOL_PHASE_END));
                            return;
                        }
                        if (event instanceof RequireUserConfirmEvent confirm) {
                            ApprovalMode approvalMode = approvalPolicyResolver == null
                                    ? ApprovalMode.SELF
                                    : approvalPolicyResolver.resolve(
                                            agentId, confirm.getToolCalls());
                            PendingConfirmation pending = confirmationStore.create(
                                    agentId,
                                    sessionId,
                                    userId,
                                    approvalMode,
                                    runId,
                                    confirm.getReplyId(),
                                    confirm.getToolCalls());
                            status.set(ChatStreamEvent.STATUS_WAITING);
                            sink.next(ChatStreamEvent.confirm(
                                    pending.confirmationId(),
                                    pending.replyId(),
                                    confirmationTools(pending.toolCalls()),
                                    pending.expiresAtMs(),
                                    pending.approvalMode()));
                            return;
                        }
                        if (event instanceof AgentResultEvent result) {
                            if (!streamedText.get()
                                    && !ChatStreamEvent.STATUS_WAITING.equals(status.get())
                                    && result.getResult() != null) {
                                String text = result.getResult().getTextContent();
                                if (text != null && !text.isEmpty()) {
                                    streamedText.set(true);
                                    sink.next(ChatStreamEvent.delta(text));
                                }
                            }
                        }
                    })
                    .onErrorResume(err -> {
                        if (executionCancelled(runId)) {
                            status.set(ChatStreamEvent.STATUS_CANCELLED);
                            log.info("[Chat] 用户取消导致执行异常收口 run={} err={}",
                                    runId, err.getClass().getSimpleName());
                            return Flux.empty();
                        }
                        status.set(ChatStreamEvent.STATUS_ERROR);
                        String summary = err.getClass().getSimpleName()
                                + (err.getMessage() == null ? "" : ": " + err.getMessage());
                        log.error("[Chat] 失败 run={} agent={} session={} err={}",
                                runId, agentId, sessionId, summary, err);
                        return Flux.just(ChatStreamEvent.error(summary));
                    })
                    .concatWith(Flux.defer(() -> {
                        long elapsedMs = System.currentTimeMillis() - startedAt;
                        String finalStatus = finalStatus(runId, status.get());
                        log.info("[Chat] 结束 run={} agent={} session={} status={} elapsedMs={}",
                                runId, agentId, sessionId, finalStatus, elapsedMs);
                        return Flux.just(ChatStreamEvent.done(finalStatus, elapsedMs));
                    }));

            return Flux.concat(
                    Flux.just(ChatStreamEvent.run(agentId, sessionId, userId, runId, startedAt)),
                    body);
        });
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
