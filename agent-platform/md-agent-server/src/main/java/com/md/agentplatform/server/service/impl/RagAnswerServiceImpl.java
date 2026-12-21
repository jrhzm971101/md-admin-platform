package com.md.agentplatform.server.service.impl;

import com.md.agentplatform.model.chat.response.ChatStreamEvent;
import com.md.agentplatform.model.rag.request.RagAnswerRequest;
import com.md.agentplatform.model.rag.response.RagAnswerResponse;
import com.md.agentplatform.model.rag.response.RagResourceView;
import com.md.agentplatform.model.rag.response.RagSearchHit;
import com.md.agentplatform.server.chat.ChatStreamService;
import com.md.agentplatform.server.common.UserFacingErrors;
import com.md.agentplatform.server.model.DbModelFactory;
import com.md.agentplatform.server.model.ModelIdentity;
import com.md.agentplatform.server.service.IntelligentRetrievalService;
import com.md.agentplatform.server.service.RagAnswerRecordService;
import com.md.agentplatform.server.service.RagAnswerService;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 知识问答统一入口。
 *
 * <h2>为什么要由后端一次完成</h2>
 * 页面原先先调检索、再把命中内容拼进 Agent 请求。这样答案质量同时受前端拼接、
 * Agent 配置和提示词影响，离线评测拿不到一份稳定、可复现的完整样本。
 * 现在检索、提示词、生成和引用都在同一服务内完成，两种模式共享检索参数与提示词版本，
 * 唯一变化的维度就是“基础模型”还是“Agent”。
 *
 * <h2>两种模式</h2>
 * <ul>
 *   <li>{@code MODEL}：通过 {@link DbModelFactory} 解析平台模型，直接调用模型输出；</li>
 *   <li>{@code AGENT}：通过 {@link ChatStreamService} 调用 Agent，保留执行链路与会话能力。</li>
 * </ul>
 * 两边拿到的资料、引用顺序和系统约束完全相同，因此可以直接比较生成效果。
 */
@Service
public class RagAnswerServiceImpl implements RagAnswerService {

    private static final Logger log = LoggerFactory.getLogger(RagAnswerServiceImpl.class);
    static final String PROMPT_VERSION = "rag-answer-v1";
    private static final int DEFAULT_LIMIT = 8;
    private static final int MAX_LIMIT = 20;
    private static final Duration GENERATION_TIMEOUT = Duration.ofMinutes(2);

    private static final String SYSTEM_PROMPT = """
            你是企业知识库问答助手。你只能依据本次提供的内部知识库资料回答。
            必须遵守以下规则：
            1. 使用资料中的事实作答，不要补充资料之外的知识；
            2. 每条关键结论使用 [1]、[2] 这样的编号标注来源；
            3. 资料不足时明确说明“知识库中没有足够信息”，不要猜测；
            4. 如果提供了资料但没有命中，只说明未找到可引用的知识库内容。
            """;

    private final IntelligentRetrievalService retrieval;
    private final DbModelFactory modelFactory;
    private final ChatStreamService chatStreamService;
    private final RagAnswerRecordService answerRecords;

    public RagAnswerServiceImpl(
            IntelligentRetrievalService retrieval,
            DbModelFactory modelFactory,
            ChatStreamService chatStreamService,
            RagAnswerRecordService answerRecords) {
        this.retrieval = retrieval;
        this.modelFactory = modelFactory;
        this.chatStreamService = chatStreamService;
        this.answerRecords = answerRecords;
    }

    @Override
    public RagAnswerResponse answer(RagAnswerRequest request, String userId) {
        return answerInternal(request, userId, false);
    }

    @Override
    public RagAnswerResponse answerForEvaluation(RagAnswerRequest request, String userId) {
        return answerInternal(request, userId, true);
    }

    /**
     * RAG 流式主链路。
     *
     * <p>检索仍在 boundedElastic 上阻塞执行；检索完成后先发 run 和 resource，
     * 后续才订阅真实模型/Agent 流。这样页面可以在正文生成前看到命中的图片或视频封面，
     * 同时不改变现有 BM25+稀疏+稠密 RRF 的检索口径。
     */
    @Override
    public Flux<ChatStreamEvent> stream(RagAnswerRequest request, String userId) {
        return Mono.fromCallable(() -> prepareStream(request, userId))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(prepared -> {
                    Flux<ChatStreamEvent> head = Flux.concat(
                            Flux.just(ChatStreamEvent.ragRun(
                                    prepared.queryId(),
                                    prepared.mode(),
                                    new ChatStreamEvent.RagAnswerRequestMeta(
                                            request.modelRef(), request.agentId(), request.sessionId()),
                                    prepared.startedAtMs())),
                            Flux.fromIterable(prepared.resources())
                                    .map(ChatStreamEvent::resource));
                    Flux<ChatStreamEvent> generation =
                            "AGENT".equals(prepared.mode())
                                    ? streamAgent(request, userId, prepared)
                                    : streamModel(request, prepared);
                    return Flux.concat(head, generation);
                });
    }

    private RagAnswerResponse answerInternal(
            RagAnswerRequest request,
            String userId,
            boolean evaluation) {
        if (request == null || request.query() == null || request.query().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "query 不能为空");
        }
        if (userId == null || userId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "缺少可信用户身份");
        }

        long startedNanos = System.nanoTime();
        String query = request.query().trim();
        String mode = mode(request.mode());
        int limit = safeLimit(request.limit());
        String queryId = UUID.randomUUID().toString();

        long retrievalStarted = System.nanoTime();
        List<RagSearchHit> sources = retrieval.search(query, userId, limit);
        long retrievalElapsedMs = elapsedMs(retrievalStarted);
        String prompt = answerPrompt(query, sources);

        RagAnswerResponse response;
        if ("AGENT".equals(mode)) {
            response = agentAnswer(
                    request, userId, queryId, query, prompt, sources,
                    retrievalElapsedMs, startedNanos, evaluation);
        } else {
            response = modelAnswer(
                    request, queryId, query, prompt, sources,
                    retrievalElapsedMs, startedNanos);
        }
        answerRecords.record(userId, response);
        return response;
    }

    private StreamPrepared prepareStream(RagAnswerRequest request, String userId) {
        if (request == null || request.query() == null || request.query().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "query 不能为空");
        }
        if (userId == null || userId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "缺少可信用户身份");
        }
        long startedAtMs = System.currentTimeMillis();
        long startedNanos = System.nanoTime();
        String query = request.query().trim();
        String mode = mode(request.mode());
        int limit = safeLimit(request.limit());
        String queryId = UUID.randomUUID().toString();
        long retrievalStarted = System.nanoTime();
        List<RagSearchHit> sources = retrieval.search(query, userId, limit);
        long retrievalElapsedMs = elapsedMs(retrievalStarted);
        return new StreamPrepared(
                queryId,
                mode,
                query,
                userId,
                answerPrompt(query, sources),
                List.copyOf(sources),
                mergeResources(sources),
                startedAtMs,
                startedNanos,
                retrievalElapsedMs);
    }

    private Flux<ChatStreamEvent> streamModel(
            RagAnswerRequest request,
            StreamPrepared prepared) {
        return Flux.defer(() -> {
            String requestedRef = blankToNull(request.modelRef());
            if (requestedRef == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "标准问答必须指定 modelRef");
            }
            Model model = modelFactory.resolve(requestedRef);
            ModelIdentity identity = model instanceof ModelIdentity candidate ? candidate : null;
            long generationStarted = System.nanoTime();
            StringBuilder answer = new StringBuilder();
            AtomicReference<ChatUsage> latestUsage = new AtomicReference<>();
            AtomicReference<RagAnswerResponse> finalResponse = new AtomicReference<>();
            List<Msg> messages = List.of(
                    Msg.builder().role(MsgRole.SYSTEM).textContent(SYSTEM_PROMPT).build(),
                    Msg.builder().role(MsgRole.USER).textContent(prepared.prompt()).build());

            Flux<ChatStreamEvent> deltas = model.stream(messages, List.of(), GenerateOptions.builder().build())
                    .timeout(GENERATION_TIMEOUT)
                    .concatMap(response -> {
                        StringBuilder delta = new StringBuilder();
                        if (response.getContent() != null) {
                            response.getContent().forEach(block -> {
                                if (block instanceof TextBlock text && text.getText() != null) {
                                    delta.append(text.getText());
                                }
                            });
                        }
                        if (response.getUsage() != null) {
                            latestUsage.set(response.getUsage());
                        }
                        if (delta.isEmpty()) {
                            return Flux.empty();
                        }
                        answer.append(delta);
                        return Flux.just(ChatStreamEvent.delta(delta.toString()));
                    });
            Flux<ChatStreamEvent> completion = Mono.fromCallable(() -> {
                String text = answer.toString().trim();
                if (text.isEmpty()) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_GATEWAY, "基础模型没有返回有效答案");
                }
                ChatUsage usage = latestUsage.get();
                RagAnswerResponse response = response(
                        prepared.queryId(), prepared.query(), "MODEL", text,
                        requestedRef,
                        identity == null ? model.getModelName() : identity.modelName(),
                        identity == null ? null : identity.provider(),
                        null, null, null,
                        prepared.sources(),
                        prepared.resources(),
                        prepared.retrievalElapsedMs(),
                        elapsedMs(generationStarted),
                        elapsedMs(prepared.startedNanos()),
                        usage == null ? 0 : usage.getInputTokens(),
                        usage == null ? 0 : usage.getOutputTokens());
                finalResponse.set(response);
                answerRecords.record(prepared.userId(), response);
                return ChatStreamEvent.result(response);
            }).subscribeOn(Schedulers.boundedElastic()).flux();
            Flux<ChatStreamEvent> done = Mono.fromCallable(() -> {
                RagAnswerResponse response = finalResponse.get();
                return ChatStreamEvent.done(
                        ChatStreamEvent.STATUS_DONE,
                        response == null ? elapsedMs(prepared.startedNanos()) : response.elapsedMs());
            }).subscribeOn(Schedulers.boundedElastic()).flux();
            return Flux.concat(deltas, completion, done)
                    .onErrorResume(error -> streamFailure(error, prepared.startedNanos()));
        });
    }

    private Flux<ChatStreamEvent> streamAgent(
            RagAnswerRequest request,
            String userId,
            StreamPrepared prepared) {
        return Flux.defer(() -> {
            String agentId = blankToNull(request.agentId());
            if (agentId == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Agent 模式必须指定 agentId");
            }
            if (!chatStreamService.hasAgent(agentId)) {
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Agent 不存在或未装配: " + agentId);
            }
            String sessionId = blankToNull(request.sessionId());
            if (sessionId == null) {
                sessionId = "rag-" + UUID.randomUUID().toString().substring(0, 8);
            }
            long generationStarted = System.nanoTime();
            StringBuilder answer = new StringBuilder();
            AtomicReference<String> effectiveSession = new AtomicReference<>(sessionId);
            AtomicReference<String> runId = new AtomicReference<>();
            AtomicReference<String> failure = new AtomicReference<>();
            AtomicReference<RagAnswerResponse> finalResponse = new AtomicReference<>();
            String requestedSession = sessionId;

            Flux<ChatStreamEvent> upstream = chatStreamService
                    .chat(agentId, SYSTEM_PROMPT + "\n\n" + prepared.prompt(), requestedSession, userId)
                    .timeout(GENERATION_TIMEOUT)
                    .concatMap(event -> switch (event.type()) {
                        case ChatStreamEvent.TYPE_RUN -> {
                            effectiveSession.set(valueOr(event.data().get("sessionId"), requestedSession));
                            runId.set(valueOr(event.data().get("runId"), ""));
                            yield Flux.empty();
                        }
                        case ChatStreamEvent.TYPE_DELTA -> {
                            String delta = valueOr(event.data().get("text"), "");
                            answer.append(delta);
                            yield delta.isEmpty() ? Flux.empty() : Flux.just(event);
                        }
                        case ChatStreamEvent.TYPE_ERROR -> {
                            failure.set(valueOr(event.data().get("message"), "Agent 回答失败"));
                            yield Flux.empty();
                        }
                        case ChatStreamEvent.TYPE_CONFIRM -> {
                            failure.set("知识问答不允许交互式工具确认");
                            yield Flux.empty();
                        }
                        default -> Flux.empty();
                    });
            Flux<ChatStreamEvent> completion = Mono.fromCallable(() -> {
                if (failure.get() != null) {
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, failure.get());
                }
                String text = answer.toString().trim();
                if (text.isEmpty()) {
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Agent 没有返回有效答案");
                }
                RagAnswerResponse response = response(
                        prepared.queryId(), prepared.query(), "AGENT", text,
                        null, null, null,
                        agentId, effectiveSession.get(), blankToNull(runId.get()),
                        prepared.sources(), prepared.resources(),
                        prepared.retrievalElapsedMs(),
                        elapsedMs(generationStarted),
                        elapsedMs(prepared.startedNanos()),
                        0, 0);
                finalResponse.set(response);
                answerRecords.record(userId, response);
                return ChatStreamEvent.result(response);
            }).subscribeOn(Schedulers.boundedElastic()).flux();
            Flux<ChatStreamEvent> done = Mono.fromCallable(() -> {
                RagAnswerResponse response = finalResponse.get();
                return ChatStreamEvent.done(
                        ChatStreamEvent.STATUS_DONE,
                        response == null ? elapsedMs(prepared.startedNanos()) : response.elapsedMs());
            }).subscribeOn(Schedulers.boundedElastic()).flux();
            return Flux.concat(upstream, completion, done)
                    .onErrorResume(error -> streamFailure(error, prepared.startedNanos()));
        });
    }

    private Flux<ChatStreamEvent> streamFailure(Throwable error, long startedNanos) {
        String message = UserFacingErrors.forRagAnswer(error);
        log.error("[RAG] 流式回答失败: {}", message, error);
        return Flux.just(
                ChatStreamEvent.error(message),
                ChatStreamEvent.done(ChatStreamEvent.STATUS_ERROR, elapsedMs(startedNanos)));
    }

    private RagAnswerResponse modelAnswer(
            RagAnswerRequest request,
            String queryId,
            String query,
            String prompt,
            List<RagSearchHit> sources,
            long retrievalElapsedMs,
            long startedNanos) {
        String requestedRef = blankToNull(request.modelRef());
        if (requestedRef == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "标准问答必须指定 modelRef");
        }
        String effectiveRef = requestedRef;
        Model model = modelFactory.resolve(requestedRef);
        ModelIdentity identity = model instanceof ModelIdentity candidate ? candidate : null;

        long generationStarted = System.nanoTime();
        AtomicReference<ChatUsage> latestUsage = new AtomicReference<>();
        StringBuilder answer = new StringBuilder();
        List<Msg> messages = List.of(
                Msg.builder().role(MsgRole.SYSTEM).textContent(SYSTEM_PROMPT).build(),
                Msg.builder().role(MsgRole.USER).textContent(prompt).build());

        model.stream(messages, List.of(), GenerateOptions.builder().build())
                .doOnNext(response -> {
                    if (response.getContent() != null) {
                        response.getContent().forEach(block -> {
                            if (block instanceof TextBlock text && text.getText() != null) {
                                answer.append(text.getText());
                            }
                        });
                    }
                    if (response.getUsage() != null) {
                        latestUsage.set(response.getUsage());
                    }
                })
                .blockLast(GENERATION_TIMEOUT);

        String text = answer.toString().trim();
        if (text.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "基础模型没有返回有效答案");
        }
        ChatUsage usage = latestUsage.get();
        return response(
                queryId, query, "MODEL", text,
                effectiveRef,
                identity == null ? model.getModelName() : identity.modelName(),
                identity == null ? null : identity.provider(),
                null, null, null, sources,
                resources(sources),
                retrievalElapsedMs, elapsedMs(generationStarted), elapsedMs(startedNanos),
                usage == null ? 0 : usage.getInputTokens(),
                usage == null ? 0 : usage.getOutputTokens());
    }

    private RagAnswerResponse agentAnswer(
            RagAnswerRequest request,
            String userId,
            String queryId,
            String query,
            String prompt,
            List<RagSearchHit> sources,
            long retrievalElapsedMs,
            long startedNanos,
            boolean evaluation) {
        String agentId = blankToNull(request.agentId());
        if (agentId == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Agent 模式必须指定 agentId");
        }
        if (!chatStreamService.hasAgent(agentId)) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Agent 不存在或未装配: " + agentId);
        }

        long generationStarted = System.nanoTime();
        StringBuilder answer = new StringBuilder();
        AtomicReference<String> sessionId = new AtomicReference<>();
        AtomicReference<String> runId = new AtomicReference<>();
        AtomicReference<String> failure = new AtomicReference<>();
        String targetAgentId = agentId;
        var stream = evaluation
                ? chatStreamService.evaluate(
                agentId, SYSTEM_PROMPT + "\n\n" + prompt, request.sessionId(), userId)
                : chatStreamService.chat(
                agentId, SYSTEM_PROMPT + "\n\n" + prompt, request.sessionId(), userId);
        stream
                .doOnNext(event -> {
                    switch (event.type()) {
                        case ChatStreamEvent.TYPE_RUN -> {
                            sessionId.set(text(event.data().get("sessionId")));
                            runId.set(text(event.data().get("runId")));
                        }
                        case ChatStreamEvent.TYPE_DELTA ->
                                answer.append(text(event.data().get("text")));
                        case ChatStreamEvent.TYPE_ERROR ->
                                failure.set(text(event.data().get("message")));
                        case ChatStreamEvent.TYPE_CONFIRM ->
                                failure.set("Agent 请求了人工确认，知识问答接口不允许交互式工具调用");
                        default -> {
                        }
                    }
                })
                .blockLast(GENERATION_TIMEOUT);

        if (failure.get() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, failure.get());
        }
        String text = answer.toString().trim();
        if (text.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Agent 没有返回有效答案");
        }
        return response(
                queryId, query, "AGENT", text,
                null, null, null,
                targetAgentId, sessionId.get(), runId.get(), sources,
                resources(sources),
                retrievalElapsedMs, elapsedMs(generationStarted), elapsedMs(startedNanos),
                0, 0);
    }

    private static RagAnswerResponse response(
            String queryId,
            String query,
            String mode,
            String answer,
            String modelRef,
            String modelName,
            String provider,
            String agentId,
            String sessionId,
            String runId,
            List<RagSearchHit> sources,
            List<RagResourceView> resources,
            long retrievalElapsedMs,
            long generationElapsedMs,
            long elapsedMs,
            int inputTokens,
            int outputTokens) {
        return new RagAnswerResponse(
                queryId, query, mode, PROMPT_VERSION, answer,
                modelRef, modelName, provider, agentId, sessionId, runId,
                List.copyOf(sources), List.copyOf(resources),
                retrievalElapsedMs, generationElapsedMs, elapsedMs,
                inputTokens, outputTokens);
    }

    private static String answerPrompt(String query, List<RagSearchHit> sources) {
        StringBuilder prompt = new StringBuilder("内部知识库资料：\n");
        if (sources.isEmpty()) {
            prompt.append("（本次检索没有命中任何可引用资料）\n");
        } else {
            for (int i = 0; i < sources.size(); i += 1) {
                RagSearchHit hit = sources.get(i);
                prompt.append("\n[").append(i + 1).append("] ")
                        .append(blankToNull(hit.title()) == null ? "未命名文档" : hit.title())
                        .append('\n')
                        .append("来源：")
                        .append(blankToNull(hit.sourceUrl()) == null ? "未知来源" : hit.sourceUrl())
                        .append('\n')
                        .append(resourcePrompt(hit))
                        .append("内容：")
                        .append(clip(blankToNull(hit.content()) == null
                                ? hit.summary() : hit.content(), 1800))
                        .append('\n');
            }
        }
        prompt.append("\n用户问题：").append(query);
        return prompt.toString();
    }

    private static String resourcePrompt(RagSearchHit hit) {
        if (hit.resources() == null || hit.resources().isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder("关联资源：");
        for (int i = 0; i < hit.resources().size(); i++) {
            RagResourceView resource = hit.resources().get(i);
            if (i > 0) {
                text.append("；");
            }
            text.append('[').append(resource.resourceId()).append("] ")
                    .append(blankToNull(resource.fileName()) == null
                            ? resource.modality() : resource.fileName());
            if (resource.pageNumber() != null) {
                text.append("（第 ").append(resource.pageNumber()).append(" 页）");
            }
        }
        return text.append('\n').toString();
    }

    private static int safeLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_LIMIT;
        }
        return Math.max(1, Math.min(limit, MAX_LIMIT));
    }

    private static String mode(String raw) {
        String value = raw == null || raw.isBlank() ? "MODEL" : raw.trim().toUpperCase();
        if (!"MODEL".equals(value) && !"AGENT".equals(value)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "mode 只能是 MODEL 或 AGENT");
        }
        return value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String valueOr(Object value, String fallback) {
        String text = value == null ? "" : String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    private static List<RagResourceView> resources(List<RagSearchHit> sources) {
        Map<String, RagResourceView> unique = new LinkedHashMap<>();
        for (RagSearchHit hit : sources) {
            if (hit.resources() == null) {
                continue;
            }
            for (RagResourceView resource : hit.resources()) {
                if (resource != null && resource.resourceId() != null) {
                    unique.putIfAbsent(resource.resourceId(), resource);
                }
            }
        }
        return List.copyOf(unique.values());
    }

    private static List<RagResourceView> mergeResources(List<RagSearchHit> sources) {
        return resources(sources);
    }

    private static long elapsedMs(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
    }

    private record StreamPrepared(
            String queryId,
            String mode,
            String query,
            String userId,
            String prompt,
            List<RagSearchHit> sources,
            List<RagResourceView> resources,
            long startedAtMs,
            long startedNanos,
            long retrievalElapsedMs) {
    }
}
