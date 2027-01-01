package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.alert.request.Text;

import com.md.agentplatform.model.chat.response.ChatStreamEvent;
import com.md.agentplatform.model.chat.response.ChatArtifactView;
import com.md.agentplatform.model.chat.response.ToolApprovalView;
import com.md.agentplatform.model.chat.model.ApprovalMode;
import com.md.agentplatform.model.chat.request.ChatContentPart;
import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.server.runtime.AgentRunCoordinator;
import com.md.agentplatform.server.runtime.AgentRunExecutionStore;

import com.md.agentplatform.server.agent.AgentManager;
import com.md.agentplatform.server.artifact.ArtifactService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.harness.agent.HarnessAgent;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 对话流翻译层的单元测试。
 *
 * <p>测的是「AgentEvent 事件流 → ChatStreamEvent 帧流」这条映射，不碰任何模型 / 网络：
 * 用匿名子类把 {@code AgentManager} 换成一个能吐指定事件的桩，
 * 因此这里跑的是真链路（含 defer、concatWith、onErrorResume 的组合语义），
 * 唯一被替换掉的只有「事件从哪来」。
 *
 * <p>为什么值得为这一层单独写测试：帧的<b>顺序与条数</b>是前端的硬契约 ——
 * 首帧必须是 run（前端靠它拿会话键）、末帧必须是 done（前端靠它收尾）。
 * 这类错误在编译期看不见，在页面上表现为"一直转圈"或"会话记不住"，
 * 而那时候你八成会先去怀疑前端。
 */
class ChatStreamServiceTest {

    private static final String AGENT = "t_agent";

    // ==================================================================================
    // 会话键
    // ==================================================================================

    /**
     * harness 会把会话键当成任务文件名。带冒号的键能过框架自己的校验，
     * 但在 Windows 上会让 Path.of 抛异常 —— 这条坑在企微链路上已经踩过一次。
     */
    @Test
    void sessionIdIsFileNameSafe() {
        String sessionId = ChatStreamService.resolveSessionId("single:user/1");

        assertFalse(sessionId.matches(".*[:*?\"<>|/\\\\].*"),
                "会话键含 Windows 文件名非法字符，harness 写任务文件时会崩: " + sessionId);
        assertTrue(sessionId.matches("[A-Za-z0-9._-]+"), "字符集被收敛后应当是安全集: " + sessionId);
    }

    @Test
    void sessionIdFallsBackToGeneratedAndDiffersPerCall() {
        String first = ChatStreamService.resolveSessionId(null);
        String second = ChatStreamService.resolveSessionId("   ");

        assertTrue(first.startsWith("console-"), "没给会话键时应现生成一个: " + first);
        assertNotEquals(first, second, "两次调用必须是两个会话，否则所有用户的对话会串进同一份记忆");
    }

    /** 会话键会落到磁盘路径上，必须限长（框架上限 255，这里收紧到 120 留余量）。 */
    @Test
    void sessionIdIsTruncated() {
        String sessionId = ChatStreamService.resolveSessionId("a".repeat(300));

        assertEquals(120, sessionId.length());
    }

    // ==================================================================================
    // 用户键
    // ==================================================================================

    /** 请求没带 userId 时用固定默认值：页面发起的对话在磁盘上与企微 / 飞书的天然分开。 */
    @Test
    void userIdFallsBackToConsoleWhenAbsent() {
        assertEquals(ChatStreamService.CONSOLE_USER_ID, ChatStreamService.resolveUserId(null));
        assertEquals(ChatStreamService.CONSOLE_USER_ID, ChatStreamService.resolveUserId("   "));
    }

    @Test
    void readyArtifactsAreEmittedAfterToolOutputAndBeforeDone() {
        AgentManager manager = stubManager(Flux.just(
                new TextBlockDeltaEvent("r1", "a1", "文件已生成")));
        ChatStreamService service = new ChatStreamService(manager);
        ArtifactService artifacts = mock(ArtifactService.class);
        when(artifacts.readyByRun(anyString())).thenReturn(List.of(new ChatArtifactView(
                "art-1", "turn-from-run", "结果.csv", "text/csv; charset=utf-8",
                12, "sha", "READY",
                "/api/agents/" + AGENT + "/chat/artifacts/art-1/download", Long.MAX_VALUE)));
        ReflectionTestUtils.setField(service, "artifactService", artifacts);

        List<ChatStreamEvent> events = service.chat(AGENT, "导出", "s-artifact", null)
                .collectList()
                .block();

        assertEquals(List.of("run", "delta", "artifact", "done"), types(events));
        assertTrue(String.valueOf(events.get(0).data().get("turnId")).startsWith("turn-"));
        assertEquals("art-1", events.get(2).data().get("artifactId"));
    }

    @Test
    void artifactIsEmittedImmediatelyWhenUploadToolEnds() {
        AgentManager manager = stubManager(Flux.just(
                new ToolCallStartEvent("r1", "call-upload", "artifact-upload-file"),
                new ToolResultEndEvent("r1", "call-upload", "artifact-upload-file",
                        ToolResultState.SUCCESS),
                new TextBlockDeltaEvent("r1", "a1", "已上传")));
        ChatStreamService service = new ChatStreamService(manager);
        ArtifactService artifacts = mock(ArtifactService.class);
        when(artifacts.readyByRun(anyString())).thenReturn(List.of(new ChatArtifactView(
                "art-upload", "turn-1", "报告.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                123, "sha", "READY",
                "https://jinran.tos-cn-beijing.volces.com/bucket/key?X-Tos-Signature=abc",
                Long.MAX_VALUE)));
        ReflectionTestUtils.setField(service, "artifactService", artifacts);

        List<ChatStreamEvent> events = service.chat(AGENT, "上传", "s-artifact", null)
                .collectList()
                .block();

        assertEquals(List.of("run", "tool", "tool", "artifact", "delta", "done"), types(events));
        assertEquals("art-upload", events.get(3).data().get("artifactId"));
        assertTrue(String.valueOf(events.get(3).data().get("downloadUrl")).startsWith("https://"));
    }

    @Test
    void artifactLookupFailureDoesNotBreakCompletedChat() {
        AgentManager manager = stubManager(Flux.just(
                new TextBlockDeltaEvent("r1", "a1", "回答完成")));
        ChatStreamService service = new ChatStreamService(manager);
        ArtifactService artifacts = mock(ArtifactService.class);
        when(artifacts.readyByRun(anyString())).thenThrow(new IllegalStateException("boom"));
        ReflectionTestUtils.setField(service, "artifactService", artifacts);

        List<ChatStreamEvent> events = service.chat(AGENT, "hi", "s-artifact", null)
                .collectList()
                .block();

        assertEquals(List.of("run", "delta", "done"), types(events));
        assertEquals(ChatStreamEvent.STATUS_DONE, events.get(2).data().get("status"));
    }

    /**
     * userId 会成为 harness 工作区下的一级目录，消毒标准与会话键完全一致 ——
     * 一个带斜杠的值就能让这次对话的产物写到工作区外面去。
     */
    @Test
    void userIdIsFileNameSafe() {
        String userId = ChatStreamService.resolveUserId("user:123/a\\b");

        assertFalse(userId.matches(".*[:*?\"<>|/\\\\].*"),
                "userId 消毒后不该残留路径分隔符: " + userId);
        assertTrue(userId.matches("[A-Za-z0-9._-]+"), "字符集被收敛后应当是安全集: " + userId);
    }

    /**
     * 点号序列是唯一一条「过得了字符集校验、但仍然危险」的值：
     * {@code ..} 作为目录名会让路径解析跳到上一层。直接回落默认用户，不做静默改写
     * （改写后 {@code ..} 会变成别的东西，磁盘上更难对上号）。
     */
    @Test
    void userIdFallsBackWhenDotsOnly() {
        assertEquals(ChatStreamService.CONSOLE_USER_ID, ChatStreamService.resolveUserId("."));
        assertEquals(ChatStreamService.CONSOLE_USER_ID, ChatStreamService.resolveUserId(".."));
        assertEquals(ChatStreamService.CONSOLE_USER_ID, ChatStreamService.resolveUserId("...."));
    }

    /** userId 同样要限长：它会变成目录名。 */
    @Test
    void userIdIsTruncated() {
        assertEquals(120, ChatStreamService.resolveUserId("a".repeat(300)).length());
    }

    /** run 帧要把生效的 userId 回执出去 —— 请求没带时前端看不到后端到底用了什么默认值。 */
    @Test
    void runFrameCarriesResolvedUserId() {
        ChatStreamService service = serviceWith(new AgentResultEvent(msg("x")));

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", "s-1", "user:42").collectList().block();

        assertEquals("user-42", frames.get(0).data().get("userId"),
                "run 帧要回执送进去的 userId 经过消毒后的实际值");
    }

    // ==================================================================================
    // run 回执
    // ==================================================================================

    /**
     * run 帧必须回执 runId —— 它是页面上「这条回答 → 那条链路」唯一的凭据。
     *
     * <p>少回执一个字段不会报错、页面照样渲染，只是那个链接点下去是 404。
     * 这类"看起来没坏"的缺失只有在真机上点一下才会暴露，所以按契约钉死。
     */
    @Test
    void runFrameCarriesRunId() {
        ChatStreamService service = serviceWith(new AgentResultEvent(msg("x")));

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", "s-1", null).collectList().block();

        Object runId = frames.get(0).data().get("runId");
        assertTrue(runId instanceof String, "run 帧必须带 runId: " + frames.get(0).data());
        assertTrue(String.valueOf(runId).matches(
                        "run-[0-9]{8}t[0-9]{9}[+-][0-9]{4}-[0-9a-z]{6}"),
                "runId 形状应与 TraceRunIdGenerator 一致: " + runId);
    }

    /**
     * 两次对话是两个 run，runId 必须各是各的。
     *
     * <p>这条专门盯着一个容易踩的改动：把生成 runId 的那行从 {@code Flux.defer} 里提到
     * 方法体里。那样同一个 Flux 被订阅两次会共用同一个 id，页面上两条回答指向同一条链路，
     * 而编译、单次调用都看不出问题。
     */
    @Test
    void eachConversationGetsItsOwnRunId() {
        ChatStreamService service = serviceWith(new AgentResultEvent(msg("x")));
        Flux<ChatStreamEvent> conversation = service.chat(AGENT, "hi", "s-1", null);

        Object first = conversation.collectList().block().get(0).data().get("runId");
        Object second = conversation.collectList().block().get(0).data().get("runId");

        assertNotEquals(first, second, "两次订阅必须产生两个 runId");
    }

    // ==================================================================================
    // 帧映射
    // ==================================================================================

    @Test
    void modelDeltasStayTemporaryAndAgentResultIsTheOnlyFinalFrame() {
        ChatStreamService service = serviceWith(
                new TextBlockDeltaEvent("r1", "b1", "你好"),
                new TextBlockDeltaEvent("r1", "b1", "，世界"),
                new AgentResultEvent(msg("你好，世界")));

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", "s-1", null).collectList().block();

        assertEquals(List.of("run", "delta", "delta", "final", "done"), types(frames));
        assertEquals("你好", frames.get(1).data().get("text"));
        // OnAgent 最终结果单独成 final；delta 只是可能属于中间过程的临时文本。
        assertEquals("你好，世界", frames.get(3).data().get("text"));
        // 首帧带回生效的会话键，前端靠它让第 2 轮落回同一个会话
        assertEquals("s-1", frames.get(0).data().get("sessionId"));
        assertEquals(AGENT, frames.get(0).data().get("agentId"));
        assertEquals(ChatStreamEvent.STATUS_DONE, frames.get(4).data().get("status"));
    }

    /**
     * 兜底分支：有的模型 / 配置不产生 TextBlockDelta，只在最后一次性给出全文。
     * 只认 delta 的话页面会一直空白到 done，看起来像「agent 没回话」。
     */
    @Test
    void wholeResultIsEmittedWhenNoDeltaArrived() {
        ChatStreamService service = serviceWith(new AgentResultEvent(msg("完整回答")));

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", null, null).collectList().block();

        assertEquals(List.of("run", "final", "done"), types(frames));
        assertEquals("完整回答", frames.get(1).data().get("text"));
    }

    /**
     * 工具帧必须带 callId：同一轮里并行调多个工具时，结束事件不保证与开始事件相邻，
     * 页面要靠 id 才能把「结束了哪一个」对上号。
     */
    @Test
    void toolEventsCarryCallIdAndPhase() {
        ChatStreamService service = serviceWith(
                new ToolCallStartEvent("r1", "call-1", "k8s_check"),
                new ToolResultEndEvent("r1", "call-1", "k8s_check", ToolResultState.SUCCESS));

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", null, null).collectList().block();

        assertEquals(List.of("run", "tool", "tool", "done"), types(frames));
        assertEquals("call-1", frames.get(1).data().get("callId"));
        assertEquals("k8s_check", frames.get(1).data().get("name"));
        assertEquals(ChatStreamEvent.TOOL_PHASE_START, frames.get(1).data().get("phase"));
        assertEquals(ChatStreamEvent.TOOL_PHASE_END, frames.get(2).data().get("phase"));
        assertEquals(ToolResultState.SUCCESS.name(), frames.get(2).data().get("state"));
    }

    @Test
    void subagentDispatchIsOnlyAKeyNodeAndNeverBecomesAResultFrame() {
        ChatStreamService service = serviceWith(
                new ToolCallStartEvent("r1", "call-sub", "agent_spawn"),
                new ToolResultEndEvent("r1", "call-sub", "agent_spawn", ToolResultState.SUCCESS),
                new AgentResultEvent(msg("主 Agent 最终结论")));

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", "s-sub", null)
                .collectList().block();

        assertEquals(List.of("run", "tool", "tool", "final", "done"), types(frames));
        assertEquals("subagent", frames.get(1).data().get("kind"));
        assertEquals("subagent", frames.get(2).data().get("kind"));
        assertEquals("主 Agent 最终结论", frames.get(3).data().get("text"));
    }

    @Test
    void harnessSuppressesRawToolFramesAndLeavesProgressToMilestones() {
        HarnessAgent harness = mock(HarnessAgent.class);
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name);
            }

            @Override
            public io.agentscope.core.agent.Agent get(String name) {
                return AGENT.equals(name) ? harness : null;
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                return Flux.just(
                        new ToolCallStartEvent("r1", "call-read", "read_file"),
                        new ToolResultEndEvent("r1", "call-read", "read_file",
                                ToolResultState.SUCCESS),
                        new AgentResultEvent(msg("完成")));
            }
        };
        ChatStreamService service = new ChatStreamService(manager);

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", "s-harness", null)
                .collectList()
                .block();

        assertEquals(List.of("run", "final", "done"), types(frames),
                "Harness 的普通工具事件不应再逐条变成聊天 tool 帧");
        assertEquals("完成", frames.get(1).data().get("text"));
    }

    @Test
    void harnessDoesNotLeakForwardedSubagentTextOrResultIntoParentAnswer() {
        HarnessAgent harness = mock(HarnessAgent.class);
        AgentEvent childDelta = new TextBlockDeltaEvent("child-r", "child-b", "## 子 Agent 长回答")
                .withSource("console-1/code_agent/sub-1");
        AgentEvent childResult = new AgentResultEvent(msg("## 子 Agent 最终回答"))
                .withSource("console-1/code_agent/sub-1");
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name);
            }

            @Override
            public io.agentscope.core.agent.Agent get(String name) {
                return AGENT.equals(name) ? harness : null;
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                return Flux.just(
                        childDelta,
                        childResult,
                        new TextBlockDeltaEvent("parent-r", "parent-b", "主 Agent 最终回答"),
                        new AgentResultEvent(msg("主 Agent 最终回答")));
            }
        };
        ChatStreamService service = new ChatStreamService(manager);

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", "s-harness", null)
                .collectList()
                .block();

        assertEquals(List.of("run", "delta", "final", "done"), types(frames),
                "子 Agent 的 delta/final 不能进入父对话正文");
        assertEquals("主 Agent 最终回答", frames.get(1).data().get("text"));
        assertEquals("主 Agent 最终回答", frames.get(2).data().get("text"));
    }

    @Test
    void sseDisconnectKeepsBackgroundRunAliveAndAllowsReattach() {
        Sinks.Many<AgentEvent> source = Sinks.many().unicast().onBackpressureBuffer();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name);
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                return source.asFlux().doOnCancel(() -> cancelled.set(true));
            }
        };
        ChatStreamService service = new ChatStreamService(manager);

        List<ChatStreamEvent> live = new java.util.concurrent.CopyOnWriteArrayList<>();
        Disposable subscriber = service.chatDetached(AGENT, "后台继续执行", "s-bg", null)
                .subscribe(live::add);
        String runId = String.valueOf(live.get(0).data().get("runId"));
        subscriber.dispose();
        assertFalse(cancelled.get(), "SSE 断开不应取消后台 Agent 执行");

        source.tryEmitNext(new TextBlockDeltaEvent("r1", "a1", "后台输出"));
        source.tryEmitNext(new AgentResultEvent(msg("后台完成")));
        source.tryEmitComplete();

        List<ChatStreamEvent> replayed = service.attachRun(AGENT, runId, "console")
                .collectList()
                .block(Duration.ofSeconds(2));
        assertFalse(cancelled.get());
        assertEquals(List.of("run", "delta", "final", "done"), types(replayed));
        assertEquals("后台完成", replayed.get(2).data().get("text"));
        service.shutdownDetachedRuns();
    }

    @Test
    void confirmationEventBecomesConfirmFrameAndWaitingDone() {
        ToolUseBlock toolCall = new ToolUseBlock(
                "call-1", "delete_pod", Map.of("environment", "prod"));
        ChatStreamService service = serviceWith(new RequireUserConfirmEvent(
                "reply-1", List.of(toolCall)));

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", "s-1", null)
                .collectList()
                .block();

        assertEquals(List.of("run", "confirm", "done"), types(frames));
        assertTrue(String.valueOf(frames.get(1).data().get("confirmationId")).startsWith("cfm-"));
        assertEquals("reply-1", frames.get(1).data().get("replyId"));
        assertEquals(ChatStreamEvent.STATUS_WAITING, frames.get(2).data().get("status"));
    }

    /**
     * 框架可能在“发出确认事件后仍继续执行”并最终产出 AgentResultEvent。
     * 最终结果一旦到达，整轮就必须以 DONE 收口、落最终回答，并把遗留确认工单过期。
     */
    @Test
    void finalResultAfterConfirmationStillDeliversAnswerAndClosesPendingConfirmation() {
        ToolUseBlock toolCall = new ToolUseBlock(
                "call-1", "delete_pod", Map.of("environment", "prod"));
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        ChatStreamService service = new ChatStreamService(
                stubManager(Flux.just(
                        new RequireUserConfirmEvent("reply-1", List.of(toolCall)),
                        new AgentResultEvent(msg("最终结论")))),
                store);
        ChatMessageArchiveService archive = mock(ChatMessageArchiveService.class);
        ReflectionTestUtils.setField(service, "messageArchive", archive);

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", "s-1", "admin")
                .collectList()
                .block();

        assertEquals(List.of("run", "confirm", "final", "done"), types(frames));
        assertEquals(ChatStreamEvent.STATUS_DONE, frames.get(3).data().get("status"));
        assertEquals("最终结论", frames.get(2).data().get("text"));
        verify(archive).completeTurn(
                anyString(), eq(AGENT), eq("admin"), eq("s-1"), anyString(),
                eq("最终结论"), any());
        assertTrue(store.list().isEmpty(), "最终回答到达后不应继续留下待确认工单");
        assertEquals(PendingConfirmation.STATUS_EXPIRED,
                store.listHistory(10).get(0).status());
    }

    @Test
    void permissionAskingResultKeepsConfirmationPendingInsteadOfFinishingAsSuccess() {
        ToolUseBlock toolCall = new ToolUseBlock(
                "call-push", "git-push", Map.of("environment", "uat", "repoDir", "lms"));
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        AgentResultEvent asking = new AgentResultEvent(
                msg("等待用户确认 git-push")
                        .withGenerateReason(GenerateReason.PERMISSION_ASKING));
        ChatStreamService service = new ChatStreamService(
                stubManager(Flux.just(
                        new RequireUserConfirmEvent("reply-push", List.of(toolCall)),
                        asking)),
                store);
        ChatMessageArchiveService archive = mock(ChatMessageArchiveService.class);
        ReflectionTestUtils.setField(service, "messageArchive", archive);

        List<ChatStreamEvent> frames = service.chat(AGENT, "push", "s-1", "admin")
                .collectList()
                .block();

        assertEquals(List.of("run", "confirm", "done"), types(frames),
                "PERMISSION_ASKING 不是最终结论，不能产生 final 帧");
        assertEquals(ChatStreamEvent.STATUS_WAITING, frames.get(2).data().get("status"));
        assertEquals(1, store.list().size(), "等待审批期间确认单必须保持 PENDING");
        assertEquals(PendingConfirmation.STATUS_PENDING,
                store.listHistory(10).get(0).status());
        org.mockito.Mockito.verify(archive, org.mockito.Mockito.never())
                .completeTurn(anyString(), anyString(), anyString(), anyString(),
                        anyString(), anyString(), any());
    }

    /**
     * 子 Agent 的确认事件会被 Harness 转发进父事件流。应创建带子 Agent 目标的工单，
     * 但不能把仍在运行的父 run 置为 WAITING，也不能把子 Agent 的正文透传给父页面。
     */
    @Test
    void forwardedSubagentConfirmationCreatesWorkOrderWithoutPausingParent() {
        ToolUseBlock toolCall = new ToolUseBlock(
                "child-call", "ninedata-list-datasource", Map.of("env", "uat"));
        AgentEvent childConfirm = new RequireUserConfirmEvent(
                "child-reply", List.of(toolCall))
                .withSource("console-5bcefc90/nine_data_agent/sub-child");
        AgentEvent childResult = new AgentResultEvent(msg("子 Agent 最终回答"))
                .withSource("console-5bcefc90/nine_data_agent/sub-child");
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name) || "nine_data_agent".equals(name);
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                return Flux.just(
                        childConfirm,
                        childResult,
                        new AgentResultEvent(msg("主 Agent 最终回答")));
            }
        };
        ChatStreamService service = new ChatStreamService(
                manager,
                store);

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", "s-1", null)
                .collectList()
                .block();

        assertEquals(List.of("run", "final", "done"), types(frames),
                "子 Agent 的确认事件不应弹出父会话确认框或泄露子结果");
        assertEquals("主 Agent 最终回答", frames.get(1).data().get("text"));
        assertEquals(ChatStreamEvent.STATUS_DONE, frames.get(2).data().get("status"));
        assertEquals(1, store.list().size(), "子 Agent 的确认必须进入全局确认收件箱");
        PendingConfirmation pending = store.list().get(0);
        assertEquals(AGENT, pending.agentId());
        assertEquals("nine_data_agent", pending.targetAgentName());
        assertEquals("sub-child", pending.targetSessionId());
        assertEquals("child-reply", pending.replyId());
        assertEquals("child-call", pending.toolCalls().get(0).getId());
    }

    @Test
    void confirmingSubagentWorkOrderResumesChildSession() {
        ToolUseBlock toolCall = new ToolUseBlock(
                "child-call", "ninedata-list-datasource", Map.of("env", "uat"));
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        PendingConfirmation pending = store.create(
                AGENT, "s-parent", "admin", ApprovalMode.SELF,
                "turn-parent", "run-parent", "child-reply", List.of(toolCall),
                "nine_data_agent", "sub-child");
        AtomicReference<String> resumedAgent = new AtomicReference<>();
        AtomicReference<String> resumedSession = new AtomicReference<>();
        AtomicReference<String> resumedParent = new AtomicReference<>();
        AtomicReference<String> resumedParentSession = new AtomicReference<>();
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name) || "nine_data_agent".equals(name);
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                resumedAgent.set(name);
                resumedSession.set(ctx.getSessionId());
                resumedParent.set(ctx.get(AgentManager.RESUME_PARENT_AGENT_ATTR));
                resumedParentSession.set(ctx.get(AgentManager.RESUME_PARENT_SESSION_ATTR));
                return Flux.just(new AgentResultEvent(msg("子 Agent 已继续完成")));
            }
        };
        ChatStreamService service = new ChatStreamService(manager, store);

        List<ChatStreamEvent> frames = service.confirm(
                        AGENT,
                        pending.confirmationId(),
                        "s-parent",
                        "admin",
                        List.of(new ToolConfirmationDecision("child-call", true, false)))
                .collectList()
                .block();

        assertEquals("nine_data_agent", resumedAgent.get());
        assertEquals("sub-child", resumedSession.get());
        assertEquals(AGENT, resumedParent.get(),
                "共享子 Agent 恢复时必须携带父 Agent，才能重新附着父沙箱");
        assertEquals("s-parent", resumedParentSession.get());
        assertTrue(types(frames).contains("final"));
        assertEquals("CONSUMED", store.listHistory(10).get(0).status());
        assertEquals(PendingConfirmation.RESUME_COMPLETED,
                store.listHistory(10).get(0).resumeStatus());
    }

    @Test
    void confirmingSubagentWorkOrderResumesWaitingChildRunInPlace() {
        ToolUseBlock toolCall = new ToolUseBlock(
                "child-call", "ninedata-sql-execute", Map.of("sql", "SELECT 1"));
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        PendingConfirmation pending = store.create(
                AGENT, "s-parent", "admin", ApprovalMode.SELF,
                "turn-parent", "run-parent", "child-reply", List.of(toolCall),
                "nine_data_agent", "sub-child");
        long now = System.currentTimeMillis();
        AgentRunExecutionEntity active = AgentRunExecutionEntity.start(
                "run-child-active", "nine_data_agent", "admin", "sub-child",
                "owner", null, now, now + 60_000L);
        active.waitForApproval(now, now + 600_000L);
        AgentRunExecutionStore executionStore = mock(AgentRunExecutionStore.class);
        when(executionStore.findActiveBySessionKey(active.getSessionHash())).thenReturn(active);
        AtomicReference<String> resumedRunId = new AtomicReference<>();
        AtomicReference<String> rootRunId = new AtomicReference<>();
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name) || "nine_data_agent".equals(name);
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                resumedRunId.set(ctx.get(AgentRunCoordinator.RESUME_RUN_ID_ATTR));
                rootRunId.set(ctx.get(com.md.agentplatform.server.agent.SubagentRunTracker.ROOT_RUN_ID_ATTR));
                return Flux.just(new AgentResultEvent(msg("子 Agent 已继续完成")));
            }
        };
        ChatStreamService service = new ChatStreamService(manager, store, executionStore);

        service.confirm(
                        AGENT,
                        pending.confirmationId(),
                        "s-parent",
                        "admin",
                        List.of(new ToolConfirmationDecision("child-call", true, false)))
                .collectList()
                .block();

        assertEquals("run-child-active", resumedRunId.get(),
                "子 Agent 已有 WAITING_APPROVAL 执行时必须原地恢复，不能另起新 run 撞活跃键");
        assertEquals("run-parent", rootRunId.get(),
                "原地恢复仍要保留父 rootRunId，供父屏障和 trace 子树使用");
    }

    @Test
    void resumedChildConfirmationReusesExistingWorkOrder() {
        ToolUseBlock toolCall = new ToolUseBlock(
                "child-call", "ninedata-sql-execute", Map.of("sql", "SELECT 1"));
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        PendingConfirmation existing = store.create(
                AGENT, "s-parent", "admin", ApprovalMode.SELF,
                "turn-parent", "run-parent", "child-reply", List.of(toolCall),
                "nine_data_agent", "sub-child");
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return "nine_data_agent".equals(name);
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                return Flux.just(new RequireUserConfirmEvent(
                        "child-reply", List.of(toolCall)));
            }
        };
        ChatStreamService service = new ChatStreamService(manager, store);

        List<ChatStreamEvent> frames = service.chat(
                        "nine_data_agent", "hi", "sub-child", "admin")
                .collectList()
                .block();

        assertEquals(1, store.list().size(),
                "审批恢复后的子 run 再次 Ask 不能复制一张无父上下文的顶层确认单");
        assertEquals(existing.confirmationId(), store.list().get(0).confirmationId());
        assertTrue(frames.stream().anyMatch(frame -> "confirm".equals(frame.type())
                && existing.confirmationId().equals(frame.data().get("confirmationId"))));
    }

    @Test
    void pendingInboxOnlyReturnsCurrentUsersConfirmations() {
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        ToolUseBlock toolCall = new ToolUseBlock("c1", "ninedata-list-datasource", Map.of());
        store.create(AGENT, "s-1", "alice", ApprovalMode.SELF, "t-1", "r-1",
                "reply-1", List.of(toolCall));
        store.create(AGENT, "s-2", "bob", ApprovalMode.SELF, "t-2", "r-2",
                "reply-2", List.of(toolCall));
        ChatStreamService service = new ChatStreamService(
                stubManager(Flux.empty()), store);

        assertEquals(1, service.pendingInboxForUser("alice").size());
        assertEquals("r-1", service.pendingInboxForUser("alice").get(0).runId());
        assertTrue(service.pendingInboxForUser(null).isEmpty());
    }

    @Test
    void confirmResumesWithServerStoredToolCallAndOriginalIdentity() {
        ToolUseBlock toolCall = new ToolUseBlock(
                "call-1", "delete_pod", Map.of("environment", "prod"));
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<List<Msg>> resumeInput = new AtomicReference<>();
        AtomicReference<String> resumedRunId = new AtomicReference<>();
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name);
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                if (calls.incrementAndGet() == 1) {
                    return Flux.just(new RequireUserConfirmEvent("reply-1", List.of(toolCall)));
                }
                resumeInput.set(msgs);
                resumedRunId.set(ctx.get(AgentRunCoordinator.RESUME_RUN_ID_ATTR));
                assertEquals("s-1", ctx.getSessionId());
                assertEquals("console", ctx.getUserId());
                return Flux.just(new TextBlockDeltaEvent("r2", "b2", "已拒绝"));
            }
        };
        ChatStreamService service = new ChatStreamService(manager);
        List<ChatStreamEvent> first = service.chat(AGENT, "hi", "s-1", null)
                .collectList()
                .block();
        String confirmationId = String.valueOf(first.get(1).data().get("confirmationId"));
        assertTrue(service.pendingApprovals().isEmpty(), "SELF 工单不应进入管理员审批列表");

        List<ChatStreamEvent> resumed = service.confirm(
                AGENT,
                confirmationId,
                "s-1",
                null,
                List.of(new ToolConfirmationDecision("call-1", true, true)))
                .collectList()
                .block();

        assertEquals(List.of("run", "delta", "done"), types(resumed));
        Object confirmResults = resumeInput.get().get(0).getMetadata()
                .get(Msg.METADATA_CONFIRM_RESULTS);
        assertTrue(confirmResults instanceof List<?> list && list.size() == 1);
        io.agentscope.core.event.ConfirmResult result =
                (io.agentscope.core.event.ConfirmResult) ((List<?>) confirmResults).get(0);
        assertTrue(result.isConfirmed());
        assertEquals(1, result.getRules().size(), "始终允许应携带一条工具级 ALLOW 规则");
        assertEquals(
                String.valueOf(first.get(0).data().get("runId")),
                resumedRunId.get(),
                "审批恢复必须沿用原 runId，不能把旧 run 标成功后另起一条");
    }

    /**
     * 管理员审批与用户自助确认共享同一条恢复链路，但审批人不能替换原申请人。
     */
    @Test
    void approvalCenterListsPendingAndResumesAsOriginalUser() {
        ToolUseBlock toolCall = new ToolUseBlock(
                "call-admin", "drop_table", Map.of("table", "orders"));
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<List<Msg>> resumeInput = new AtomicReference<>();
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name);
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                if (calls.incrementAndGet() == 1) {
                    return Flux.just(new RequireUserConfirmEvent("reply-admin", List.of(toolCall)));
                }
                resumeInput.set(msgs);
                assertEquals("applicant", ctx.getUserId());
                assertEquals("session-admin", ctx.getSessionId());
                return Flux.just(new TextBlockDeltaEvent("r-admin", "b-admin", "审批后继续执行"));
            }
        };
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        ApprovalPolicyResolver policyResolver = mock(ApprovalPolicyResolver.class);
        when(policyResolver.resolve(org.mockito.ArgumentMatchers.eq(AGENT),
                org.mockito.ArgumentMatchers.anyList())).thenReturn(ApprovalMode.ADMIN);
        ChatStreamService service = new ChatStreamService(
                manager, store, null, policyResolver, Runnable::run);
        List<ChatStreamEvent> first = service.chat(
                AGENT, "危险操作", "session-admin", "applicant")
                .collectList()
                .block();
        String confirmationId = String.valueOf(first.get(1).data().get("confirmationId"));

        List<ToolApprovalView> pending = service.pendingApprovals();
        assertEquals(1, pending.size());
        assertEquals("applicant", pending.get(0).userId());
        assertEquals("drop_table", pending.get(0).tools().get(0).get("name"));

        service.submitApprovalDecision(
                confirmationId,
                List.of(new ToolConfirmationDecision("call-admin", true, false)),
                "admin",
                "允许执行");

        assertEquals(0, service.pendingApprovals().size());
        assertTrue(resumeInput.get().get(0).getMetadata()
                .containsKey(Msg.METADATA_CONFIRM_RESULTS));
        ToolApprovalView history = service.approvalHistory(20).get(0);
        assertEquals("CONSUMED", history.status());
        assertEquals("APPROVED", history.decision());
        assertEquals("admin", history.decisionBy());
        assertEquals("允许执行", history.decisionNote());
        assertEquals("COMPLETED", history.resumeStatus());
        assertTrue(history.decisions().get(0).approved());
    }

    @Test
    void approvalSubmissionReturnsBeforeBackgroundAgentCompletes() throws Exception {
        ToolUseBlock toolCall = new ToolUseBlock(
                "call-background", "drop_table", Map.of("table", "orders"));
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch resumeStarted = new CountDownLatch(1);
        Sinks.Many<AgentEvent> resumedEvents = Sinks.many().unicast().onBackpressureBuffer();
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name);
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                if (calls.incrementAndGet() == 1) {
                    return Flux.just(new RequireUserConfirmEvent("reply-bg", List.of(toolCall)));
                }
                resumeStarted.countDown();
                return resumedEvents.asFlux();
            }
        };
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        ApprovalPolicyResolver policyResolver = mock(ApprovalPolicyResolver.class);
        when(policyResolver.resolve(org.mockito.ArgumentMatchers.eq(AGENT),
                org.mockito.ArgumentMatchers.anyList())).thenReturn(ApprovalMode.ADMIN);
        ChatStreamService service = new ChatStreamService(manager, store, null, policyResolver);
        List<ChatStreamEvent> waiting = service.chat(
                        AGENT, "危险操作", "session-bg", "applicant")
                .collectList()
                .block();
        String confirmationId = String.valueOf(waiting.get(1).data().get("confirmationId"));

        long started = System.nanoTime();
        var submission = service.submitApprovalDecision(
                confirmationId,
                List.of(new ToolConfirmationDecision("call-background", true, false)),
                "admin",
                null);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertEquals("ACCEPTED", submission.status());
        assertEquals("APPROVED", submission.decision());
        assertTrue(elapsedMs < 1_000, "审批提交不应等待 Agent 执行完成，实际耗时 " + elapsedMs + "ms");
        assertTrue(resumeStarted.await(3, TimeUnit.SECONDS), "后台恢复任务应已启动");
        awaitResumeStatus(service, confirmationId, "RUNNING");

        resumedEvents.tryEmitNext(new TextBlockDeltaEvent("run-bg", "block-bg", "后台完成"));
        resumedEvents.tryEmitComplete();
        ToolApprovalView completed =
                awaitResumeStatus(service, confirmationId, "COMPLETED");

        assertEquals("CONSUMED", completed.status());
        assertEquals("APPROVED", completed.decision());
        assertEquals("admin", completed.decisionBy());
        assertTrue(completed.resumeCompletedAtMs() != null);
    }

    @Test
    void backgroundResumeFailureIsStoredOnApprovalHistory() {
        ToolUseBlock toolCall = new ToolUseBlock(
                "call-failed", "drop_table", Map.of("table", "orders"));
        AtomicInteger calls = new AtomicInteger();
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name);
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                if (calls.incrementAndGet() == 1) {
                    return Flux.just(new RequireUserConfirmEvent("reply-failed", List.of(toolCall)));
                }
                return Flux.error(new IllegalStateException("模型连接失败"));
            }
        };
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        ApprovalPolicyResolver policyResolver = mock(ApprovalPolicyResolver.class);
        when(policyResolver.resolve(org.mockito.ArgumentMatchers.eq(AGENT),
                org.mockito.ArgumentMatchers.anyList())).thenReturn(ApprovalMode.ADMIN);
        ChatStreamService service = new ChatStreamService(
                manager, store, null, policyResolver, Runnable::run);
        List<ChatStreamEvent> waiting = service.chat(
                        AGENT, "危险操作", "session-failed", "applicant")
                .collectList()
                .block();
        String confirmationId = String.valueOf(waiting.get(1).data().get("confirmationId"));

        service.submitApprovalDecision(
                confirmationId,
                List.of(new ToolConfirmationDecision("call-failed", true, false)),
                "admin",
                null);

        ToolApprovalView history = service.approvalHistory(20).get(0);
        assertEquals("CONSUMED", history.status());
        assertEquals("APPROVED", history.decision());
        assertEquals("FAILED", history.resumeStatus());
        assertEquals("模型服务暂时不可达，请稍后重试", history.resumeError());
    }

    @Test
    void adminRequiredTicketRejectsSelfConfirmationWithoutConsumingIt() {
        PendingConfirmationStore store = PendingConfirmationStore.inMemory();
        ToolUseBlock toolCall = new ToolUseBlock(
                "call-delete", "delete_data", Map.of("environment", "prod"));
        PendingConfirmation pending = store.create(
                AGENT,
                "session-admin-required",
                "liuwei",
                ApprovalMode.ADMIN,
                "run-1",
                "reply-1",
                List.of(toolCall));
        AgentManager manager = new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name);
            }
        };
        ChatStreamService service = new ChatStreamService(manager, store);

        ApprovalAuthorizationException error = assertThrows(
                ApprovalAuthorizationException.class,
                () -> service.confirm(
                        AGENT,
                        pending.confirmationId(),
                        "session-admin-required",
                        "liuwei",
                        List.of(new ToolConfirmationDecision("call-delete", true, false))));

        assertEquals("ADMIN_APPROVAL_REQUIRED", error.code());
        assertEquals(1, service.pendingApprovals().size());
        assertEquals(ApprovalMode.ADMIN, service.pendingApprovals().get(0).approvalMode());
    }

    /** 思考增量与答案走不同的帧：页面上两者的展示位不同，混在一起就没法分开渲染。 */
    @Test
    void thinkingDeltaHasItsOwnFrameType() {
        ChatStreamService service = serviceWith(
                new ThinkingBlockDeltaEvent("r1", "b1", "先想一下"),
                new TextBlockDeltaEvent("r1", "b2", "答案"));

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", null, null).collectList().block();

        assertEquals(List.of("run", "thinking", "delta", "done"), types(frames));
        assertEquals("先想一下", frames.get(1).data().get("text"));
    }

    /**
     * 失败必须转成 error 帧后<b>照常收口</b>。
     *
     * <p>这点与链路 SSE 刚好相反：那边把异常抛出去是为了让前端重连补齐；
     * 这里是「一问一答」，连接断了前端只能重发请求，而重发等于把 agent 再跑一遍
     * （有副作用、要花 token）。所以异常在服务里就地转成帧，别流到连接层。
     */
    @Test
    void failureBecomesErrorFrameFollowedByErrorDone() {
        ChatStreamService service = serviceWithError(new IllegalStateException("模型超时"));

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", null, null).collectList().block();

        assertEquals(List.of("run", "error", "done"), types(frames));
        assertEquals("请求处理超时，请稍后重试", frames.get(1).data().get("message"),
                "错误摘要要给用户可执行的文案，不能带异常类名和底层堆栈");
        assertEquals(ChatStreamEvent.STATUS_ERROR, frames.get(2).data().get("status"));
    }

    @Test
    void cancellationIsReportedAsCancelledDoneInsteadOfError() {
        AgentRunExecutionStore executionStore = mock(AgentRunExecutionStore.class);
        AgentRunExecutionEntity cancelled = AgentRunExecutionEntity.start(
                "run-1", AGENT, "console", "s-1", "owner", null,
                1_800_000_000_000L, 1_800_000_030_000L);
        cancelled.requestCancel("console", "用户点击停止", 1_800_000_001_000L);
        cancelled.markCancelled(1_800_000_002_000L, "执行方已确认退出");
        when(executionStore.find(anyString())).thenReturn(cancelled);
        ChatStreamService service = new ChatStreamService(
                stubManager(Flux.error(new IllegalStateException("interrupted"))),
                PendingConfirmationStore.inMemory(),
                executionStore);

        List<ChatStreamEvent> frames = service.chat(AGENT, "hi", "s-1", null)
                .collectList()
                .block();

        assertEquals(List.of("run", "done"), types(frames));
        assertEquals(ChatStreamEvent.STATUS_CANCELLED, frames.get(1).data().get("status"));
    }

    /** 打错 agentId 要立刻失败，而不是回一条空流 —— 空流在页面上表现为「agent 不回话」。 */
    @Test
    void unknownAgentFailsFast() {
        ChatStreamService service = serviceWith(new AgentResultEvent(msg("x")));

        assertFalse(service.hasAgent("nope"));
        assertThrows(IllegalStateException.class, () -> service.chat("nope", "hi", null, null));
    }

    @Test
    void multimodalPartsReachUserMessageArchive() {
        ChatStreamService service = serviceWith(new AgentResultEvent(msg("已读取方案")));
        ChatMessageArchiveService archive = mock(ChatMessageArchiveService.class);
        ReflectionTestUtils.setField(service, "messageArchive", archive);
        ChatContentPart document = new ChatContentPart(
                "doc-1", "DOCUMENT", null, "设计方案.md", "text/markdown", "IyByZXF1aXJlbWVudA==", 13L);

        service.chatContentDetached(
                        AGENT,
                        List.of(
                                TextBlock.builder().text("看一下方案").build()),
                        List.of(document),
                        "s-doc",
                        "admin")
                .collectList()
                .block(Duration.ofSeconds(10));

        verify(archive).beginTurn(
                anyString(), eq(AGENT), eq("admin"), eq("s-doc"), anyString(),
                eq("看一下方案"), any(), eq(List.of(document)));
    }

    // ==================================================================================
    // 测试替身
    // ==================================================================================

    private static List<String> types(List<ChatStreamEvent> frames) {
        return frames.stream().map(ChatStreamEvent::type).toList();
    }

    private static ToolApprovalView awaitResumeStatus(
            ChatStreamService service,
            String confirmationId,
            String expectedStatus) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        ToolApprovalView latest = null;
        while (System.nanoTime() < deadline) {
            latest = service.approvalHistory(20).stream()
                    .filter(item -> confirmationId.equals(item.confirmationId()))
                    .findFirst()
                    .orElse(null);
            if (latest != null && expectedStatus.equals(latest.resumeStatus())) {
                return latest;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("等待审批恢复状态超时: expected=" + expectedStatus
                + ", latest=" + (latest == null ? null : latest.resumeStatus()));
    }

    private static Msg msg(String text) {
        return Msg.builder().role(MsgRole.ASSISTANT).textContent(text).build();
    }

    private static ChatStreamService serviceWith(AgentEvent... events) {
        return new ChatStreamService(stubManager(Flux.fromArray(events)));
    }

    private static ChatStreamService serviceWithError(Throwable error) {
        return new ChatStreamService(stubManager(Flux.error(error)));
    }

    /**
     * 桩 AgentManager：只替换「事件从哪来」。
     *
     * <p>用匿名子类而不是 mock 框架：本模块依赖里没有 mockito，
     * 而这里要覆盖的两个方法签名都很小，手写更直白。
     */
    private static AgentManager stubManager(Flux<AgentEvent> events) {
        return new AgentManager() {
            @Override
            public boolean exists(String name) {
                return AGENT.equals(name);
            }

            @Override
            public Flux<AgentEvent> stream(String name, List<Msg> msgs, RuntimeContext ctx) {
                return events;
            }
        };
    }
}
