package com.md.agentplatform.model.chat.response;

import com.md.agentplatform.model.chat.model.ApprovalMode;
import com.md.agentplatform.model.rag.response.RagAnswerResponse;
import com.md.agentplatform.model.rag.response.RagResourceView;

import com.md.agentplatform.model.alert.request.Text;


import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对话流的一帧 —— 页面聊天用的传输单元。
 *
 * <p><b>为什么不复用 AgentRunEvent</b>：那是「观测」语义（一次 run 的阶段边界，
 * 只增不改、带 seq 游标、可以事后回放、落库归档），这里是「传输」语义
 * （一次请求的即时输出，只在订阅期间有效，断了就没了）。
 * 两者的消费方、生命周期、字段集合完全不重叠：链路事件要靠 stage_seq / path 画调用树，
 * 对话帧要的是「这一段文本」。硬合并的结果是两边都长出一堆自己不需要的字段。
 *
 * <p>词表刻意取小，每一种都对应前端一个明确动作：
 * <ul>
 *   <li>{@code run}      —— 首帧，回执本次生效的 agent / session / 开始时刻</li>
 *   <li>{@code delta}    —— 模型临时文本增量；可能只是调用工具前的说明，不保证是最终答案</li>
 *   <li>{@code thinking} —— 思考增量，与答案分开走，页面上折叠或直接忽略</li>
 *   <li>{@code tool}     —— 工具调用的开始 / 结束，用来显示「正在做什么」</li>
 *   <li>{@code confirm}  —— 工具调用等待当前用户确认</li>
 *   <li>{@code artifact} —— 平台已保存并登记的可下载文件</li>
 *   <li>{@code final}    —— OnAgent 最终结果，只有在 AgentResultEvent 到达时才确认</li>
 *   <li>{@code resource} —— RAG 命中的知识库图片/视频资源（带短期 TOS 预览地址）</li>
 *   <li>{@code result}   —— RAG 问答的完整结构化结果，供历史和评测使用</li>
 *   <li>{@code done}     —— 收口，带最终状态与耗时；正常与异常都会来这一帧</li>
 *   <li>{@code error}    —— 失败摘要，紧跟着仍然是 {@code done}</li>
 * </ul>
 *
 * <p><b>为什么 data 是 Map 而不是给每种 type 配一个 record</b>：帧是「发给前端的 JSON 片段」，
 * 字段只会小步演进（比如以后 delta 要带引用编号、tool 要带耗时），
 * 用 Map 时改一处工厂方法就行，前端不必同步改类型定义。
 * 用 LinkedHashMap 而不是 Map.of：保序，curl 直读时字段顺序稳定。
 */
public record ChatStreamEvent(String type, Map<String, Object> data) {

    /** 首帧：本次调用的回执。 */
    public static final String TYPE_RUN = "run";
    /** 模型临时文本增量；调用工具后应被当作过程说明，而不是最终答案。 */
    public static final String TYPE_DELTA = "delta";
    /** 思考增量。 */
    public static final String TYPE_THINKING = "thinking";
    /** 工具调用状态。 */
    public static final String TYPE_TOOL = "tool";
    /** 子 Agent 的公开进度摘要；隐藏思考、参数与原始返回。 */
    public static final String TYPE_SUBAGENT_PROGRESS = "subagent_progress";
    /** 父 Agent 某个工具调用的脱敏动作摘要，用于补充只有工具名时看不懂的问题。 */
    public static final String TYPE_TOOL_ACTION = "tool_action";
    /** 工具调用等待用户确认。 */
    public static final String TYPE_CONFIRM = "confirm";
    /** Assistant 已生成的平台文件。 */
    public static final String TYPE_ARTIFACT = "artifact";
    /** OnAgent 最终结果；这是页面唯一应按正式答案展示的正文。 */
    public static final String TYPE_FINAL = "final";
    /** RAG 命中的知识库图片/视频资源。与 Agent 生成的 artifact 语义分开。 */
    public static final String TYPE_RESOURCE = "resource";
    /** RAG 流结束时的完整结构化结果，供历史落盘和离线评测复用。 */
    public static final String TYPE_RESULT = "result";
    /** 收口。 */
    public static final String TYPE_DONE = "done";
    /** 失败。 */
    public static final String TYPE_ERROR = "error";

    /** 工具阶段：开始。 */
    public static final String TOOL_PHASE_START = "start";
    /** 工具阶段：结束。 */
    public static final String TOOL_PHASE_END = "end";

    /** 收口状态：正常结束。 */
    public static final String STATUS_DONE = "DONE";
    /** 收口状态：异常结束。 */
    public static final String STATUS_ERROR = "ERROR";
    /** 本轮暂停，等待用户确认工具调用。 */
    public static final String STATUS_WAITING = "WAITING";
    /** 用户请求停止，执行方已确认退出。 */
    public static final String STATUS_CANCELLED = "CANCELLED";

    /**
     * 首帧。
     *
     * <p>sessionId 放进来是因为它对前端是<b>输入</b>：请求里没带时由后端现生成一个，
     * 前端必须拿到这个值才能让第 2 轮对话落进同一个会话（harness 的记忆按
     * (userId, sessionId) 分区）。不回传的话，多轮对话会变成每次都是新会话。
     *
     * <p>userId 放进来是<b>回执</b>：它和 sessionId 一起决定"这条对话用哪一份记忆"
     * （状态存储里两者拼成同一个键）。请求没带时前端看不到后端用了什么默认值，
     * 回执一发，页头上显示的就是实际生效的那个值。
     *
     * <p>runId 放进来是为了让页面能<b>从这条回答跳到对应的执行链路</b>：它就是
     * {@code GET /api/traces/{runId}} 里的那个 id，由本层生成、中间件照用，
     * 所以两边天然是同一个值。回执给错（或不给）的后果是链条断在最后一跳。
     */
    public static ChatStreamEvent run(String agentId, String sessionId, String userId, String runId,
                                      long startedAtMs) {
        return run(agentId, sessionId, userId, runId, "", startedAtMs);
    }

    /** 带稳定 Turn 标识的首帧；确认恢复产生的多个 run 继续使用同一个 turnId。 */
    public static ChatStreamEvent run(String agentId, String sessionId, String userId, String runId,
                                      String turnId, long startedAtMs) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("agentId", agentId);
        data.put("sessionId", sessionId);
        data.put("userId", userId);
        data.put("runId", runId);
        data.put("turnId", turnId == null ? "" : turnId);
        data.put("startedAtMs", startedAtMs);
        return new ChatStreamEvent(TYPE_RUN, data);
    }

    /** 模型临时文本增量。 */
    public static ChatStreamEvent delta(String text) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("text", text);
        return new ChatStreamEvent(TYPE_DELTA, data);
    }

    /** OnAgent 最终结果。前端收到后以正式结论替换此前的临时文本。 */
    public static ChatStreamEvent finalAnswer(String text) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("text", text);
        return new ChatStreamEvent(TYPE_FINAL, data);
    }

    /** 思考增量。 */
    public static ChatStreamEvent thinking(String text) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("text", text);
        return new ChatStreamEvent(TYPE_THINKING, data);
    }

    /**
     * 工具调用开始 / 结束。
     *
     * <p>带上 callId：同一轮里并行调多个工具时，结束事件不保证与开始事件相邻，
     * 页面要靠 id 才能把「结束了哪一个」对上号。
     */
    public static ChatStreamEvent tool(String callId, String name, String phase) {
        return tool(callId, name, phase, null, null);
    }

    /** 工具调用状态；结束帧附带工具结果状态，供页面生成低亮度过程摘要。 */
    public static ChatStreamEvent tool(String callId, String name, String phase, String state) {
        return tool(callId, name, phase, state, null);
    }

    /**
     * @param kind 过程类型；子 Agent 关键节点为 {@code subagent}，普通工具为空
     */
    public static ChatStreamEvent tool(
            String callId, String name, String phase, String state, String kind) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("callId", callId);
        data.put("name", name);
        data.put("phase", phase);
        if (state != null) {
            data.put("state", state);
        }
        if (kind != null) {
            data.put("kind", kind);
        }
        return new ChatStreamEvent(TYPE_TOOL, data);
    }

    /** 子 Agent 进度摘要，供父行动卡片在等待期间展示“后台仍在推进”。 */
    public static ChatStreamEvent subagentProgress(
            String agentId,
            int iteration,
            String phase,
            String tool,
            String summary,
            String state,
            long atMs) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("agentId", agentId);
        data.put("iteration", iteration);
        data.put("phase", phase);
        if (tool != null && !tool.isBlank()) {
            data.put("tool", tool);
        }
        if (summary != null && !summary.isBlank()) {
            data.put("summary", summary);
        }
        data.put("state", state);
        data.put("atMs", atMs);
        return new ChatStreamEvent(TYPE_SUBAGENT_PROGRESS, data);
    }

    public static ChatStreamEvent toolAction(
            String callId, String name, String summary, long atMs) {
        return toolAction(callId, name, summary, null, null, null, atMs);
    }

    /**
     * 关键工具动作的生命周期。phase=start/end 时表示同一次关键动作；
     * state 为 RUNNING / SUCCESS / ERROR 等结果状态，kind 用于区分普通工具与子 Agent 节点。
     */
    public static ChatStreamEvent toolAction(
            String callId,
            String name,
            String summary,
            String phase,
            String state,
            String kind,
            long atMs) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("callId", callId);
        data.put("name", name);
        data.put("summary", summary);
        if (phase != null && !phase.isBlank()) {
            data.put("phase", phase);
        }
        if (state != null && !state.isBlank()) {
            data.put("state", state);
        }
        if (kind != null && !kind.isBlank()) {
            data.put("kind", kind);
        }
        data.put("atMs", atMs);
        return new ChatStreamEvent(TYPE_TOOL_ACTION, data);
    }

    /** 待确认工具调用；参数来自服务端保存的原始 ToolUseBlock。 */
    public static ChatStreamEvent confirm(
            String confirmationId,
            String replyId,
            List<Map<String, Object>> tools,
            long expiresAtMs,
            ApprovalMode approvalMode) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("confirmationId", confirmationId);
        data.put("replyId", replyId);
        data.put("tools", tools);
        data.put("expiresAtMs", expiresAtMs);
        data.put("approvalMode", approvalMode == null
                ? ApprovalMode.SELF.name() : approvalMode.name());
        return new ChatStreamEvent(TYPE_CONFIRM, data);
    }

    /**
     * 文件已经上传 TOS 且元数据登记为 READY。这里只传公开视图，
     * 不把文件二进制、对象 key 或私有下载地址放进 SSE。
     */
    public static ChatStreamEvent artifact(ChatArtifactView artifact) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("artifactId", artifact.artifactId());
        data.put("turnId", artifact.turnId());
        data.put("fileName", artifact.fileName());
        data.put("mimeType", artifact.mimeType());
        data.put("sizeBytes", artifact.sizeBytes());
        data.put("sha256", artifact.sha256());
        data.put("status", artifact.status());
        data.put("downloadUrl", artifact.downloadUrl());
        if (artifact.expiresAtMs() != null) {
            data.put("expiresAtMs", artifact.expiresAtMs());
        }
        return new ChatStreamEvent(TYPE_ARTIFACT, data);
    }

    /** RAG 首帧。沿用 run 类型，额外携带一次问答的 queryId 与生成模式。 */
    public static ChatStreamEvent ragRun(
            String queryId,
            String mode,
            RagAnswerRequestMeta meta,
            long startedAtMs) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("queryId", queryId);
        data.put("mode", mode);
        data.put("modelRef", meta.modelRef());
        data.put("agentId", meta.agentId());
        data.put("sessionId", meta.sessionId());
        data.put("startedAtMs", startedAtMs);
        return new ChatStreamEvent(TYPE_RUN, data);
    }

    /** 检索完成后立即下发知识资源，页面可在文字生成前先加载图片缩略图/视频封面。 */
    public static ChatStreamEvent resource(RagResourceView resource) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("resourceId", resource.resourceId());
        data.put("modality", resource.modality());
        data.put("mimeType", resource.mimeType());
        data.put("fileName", resource.fileName());
        data.put("previewUrl", resource.previewUrl());
        data.put("thumbnailUrl", resource.thumbnailUrl());
        data.put("pageNumber", resource.pageNumber());
        data.put("timeStartMs", resource.timeStartMs());
        data.put("timeEndMs", resource.timeEndMs());
        data.put("caption", resource.caption());
        data.put("ocrText", resource.ocrText());
        data.put("status", resource.status());
        data.put("expiresAtMs", resource.expiresAtMs());
        return new ChatStreamEvent(TYPE_RESOURCE, data);
    }

    /** 完整 RAG 结果。放在 done 前发送，避免前端重复拼装评测字段。 */
    public static ChatStreamEvent result(RagAnswerResponse response) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("response", response);
        return new ChatStreamEvent(TYPE_RESULT, data);
    }

    public record RagAnswerRequestMeta(
            String modelRef,
            String agentId,
            String sessionId) {
    }

    /** 收口。 */
    public static ChatStreamEvent done(String status, long elapsedMs) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", status);
        data.put("elapsedMs", elapsedMs);
        return new ChatStreamEvent(TYPE_DONE, data);
    }

    /** 失败摘要。 */
    public static ChatStreamEvent error(String message) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("message", message);
        return new ChatStreamEvent(TYPE_ERROR, data);
    }
}
