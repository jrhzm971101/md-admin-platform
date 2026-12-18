package com.md.agentplatform.server.service.impl;

import com.md.agentplatform.model.chat.response.ChatStreamEvent;
import com.md.agentplatform.model.rag.request.RagAnswerRequest;
import com.md.agentplatform.model.rag.response.RagAnswerResponse;
import com.md.agentplatform.model.rag.response.RagSearchHit;
import com.md.agentplatform.server.chat.ChatStreamService;
import com.md.agentplatform.server.model.DbModelFactory;
import com.md.agentplatform.server.service.IntelligentRetrievalService;
import com.md.agentplatform.server.service.RagAnswerRecordService;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.Model;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagAnswerServiceImplTest {

    private static final RagSearchHit HIT = new RagSearchHit(
            "chunk-1",
            "doc-1",
            "报销制度",
            "先主管审批，再由财务复核。",
            "报销审批流程",
            "https://wiki.example.com/1",
            "wiki",
            "wiki",
            "FIN",
            0.9,
            List.of());

    @Test
    void modelModeUsesTrustedUserForRetrievalAndReturnsEvaluationFields() {
        IntelligentRetrievalService retrieval = mock(IntelligentRetrievalService.class);
        DbModelFactory modelFactory = mock(DbModelFactory.class);
        ChatStreamService chat = mock(ChatStreamService.class);
        RagAnswerRecordService records = mock(RagAnswerRecordService.class);
        Model model = mock(Model.class);

        when(retrieval.search("怎么报销", "user-1", 8)).thenReturn(List.of(HIT));
        when(modelFactory.resolve("model-a")).thenReturn(model);
        when(model.getModelName()).thenReturn("model-a-upstream");
        when(model.stream(anyList(), anyList(), any())).thenReturn(Flux.just(
                ChatResponse.builder()
                        .content(List.of(TextBlock.builder()
                                .text("先主管审批，再由财务复核。[1]")
                                .build()))
                        .usage(new ChatUsage(120, 30, 2.0))
                        .build()));

        RagAnswerServiceImpl service = new RagAnswerServiceImpl(
                retrieval, modelFactory, chat, records);
        RagAnswerResponse response = service.answer(
                new RagAnswerRequest("怎么报销", "MODEL", "model-a", null, 8, null),
                "user-1");

        assertEquals("MODEL", response.mode());
        assertEquals("先主管审批，再由财务复核。[1]", response.answer());
        assertEquals("model-a", response.modelRef());
        assertEquals("model-a-upstream", response.modelName());
        assertEquals(1, response.sources().size());
        assertEquals(120, response.inputTokens());
        assertEquals(30, response.outputTokens());
        assertNull(response.agentId());
        verify(retrieval).search("怎么报销", "user-1", 8);
        verify(chat, never()).chat(any(), any(), any(), any());
        verify(records).record(eq("user-1"), any());
    }

    @Test
    void streamModeEmitsDeltaResultAndDoneInOrder() {
        IntelligentRetrievalService retrieval = mock(IntelligentRetrievalService.class);
        DbModelFactory modelFactory = mock(DbModelFactory.class);
        ChatStreamService chat = mock(ChatStreamService.class);
        RagAnswerRecordService records = mock(RagAnswerRecordService.class);
        Model model = mock(Model.class);
        when(retrieval.search("怎么报销", "user-stream", 8)).thenReturn(List.of(HIT));
        when(modelFactory.resolve("model-a")).thenReturn(model);
        when(model.getModelName()).thenReturn("model-a-upstream");
        when(model.stream(anyList(), anyList(), any())).thenReturn(Flux.just(
                ChatResponse.builder()
                        .content(List.of(TextBlock.builder()
                                .text("流式回答 [1]")
                                .build()))
                        .build()));

        RagAnswerServiceImpl service = new RagAnswerServiceImpl(
                retrieval, modelFactory, chat, records);
        List<ChatStreamEvent> events = service.stream(
                        new RagAnswerRequest("怎么报销", "MODEL", "model-a", null, 8, null),
                        "user-stream")
                .collectList()
                .block();

        assertEquals(
                List.of(
                        ChatStreamEvent.TYPE_RUN,
                        ChatStreamEvent.TYPE_DELTA,
                        ChatStreamEvent.TYPE_RESULT,
                        ChatStreamEvent.TYPE_DONE),
                events.stream().map(ChatStreamEvent::type).toList());
        assertEquals("流式回答 [1]", events.get(1).data().get("text"));
        RagAnswerResponse response =
                (RagAnswerResponse) events.get(2).data().get("response");
        assertEquals("MODEL", response.mode());
        assertEquals("流式回答 [1]", response.answer());
    }

    @Test
    void modelModeRequiresAnExplicitModelSelection() {
        IntelligentRetrievalService retrieval = mock(IntelligentRetrievalService.class);
        DbModelFactory modelFactory = mock(DbModelFactory.class);
        ChatStreamService chat = mock(ChatStreamService.class);
        RagAnswerRecordService records = mock(RagAnswerRecordService.class);
        when(retrieval.search("怎么报销", "user-4", 8)).thenReturn(List.of(HIT));

        RagAnswerServiceImpl service = new RagAnswerServiceImpl(
                retrieval, modelFactory, chat, records);

        assertThrows(ResponseStatusException.class, () -> service.answer(
                new RagAnswerRequest("怎么报销", "MODEL", null, null, 8, null),
                "user-4"));
    }

    @Test
    void agentModeUsesTheSameSourcesAndTrustedUser() {
        IntelligentRetrievalService retrieval = mock(IntelligentRetrievalService.class);
        DbModelFactory modelFactory = mock(DbModelFactory.class);
        ChatStreamService chat = mock(ChatStreamService.class);
        RagAnswerRecordService records = mock(RagAnswerRecordService.class);

        when(retrieval.search("怎么报销", "user-2", 6)).thenReturn(List.of(HIT));
        when(chat.hasAgent("rag_agent")).thenReturn(true);
        when(chat.chat(eq("rag_agent"), any(), eq("session-1"), eq("user-2")))
                .thenReturn(Flux.just(
                        ChatStreamEvent.run(
                                "rag_agent", "session-1", "user-2", "run-1", 1L),
                        ChatStreamEvent.delta("请先提交发票。[1]"),
                        ChatStreamEvent.done(ChatStreamEvent.STATUS_DONE, 12L)));

        RagAnswerServiceImpl service = new RagAnswerServiceImpl(
                retrieval, modelFactory, chat, records);
        RagAnswerResponse response = service.answer(
                new RagAnswerRequest(
                        "怎么报销", "AGENT", null, "rag_agent", 6, "session-1"),
                "user-2");

        assertEquals("AGENT", response.mode());
        assertEquals("请先提交发票。[1]", response.answer());
        assertEquals("rag_agent", response.agentId());
        assertEquals("session-1", response.sessionId());
        assertEquals("run-1", response.runId());
        assertEquals(1, response.sources().size());
        verify(retrieval).search("怎么报销", "user-2", 6);
        verify(chat).chat(eq("rag_agent"), any(), eq("session-1"), eq("user-2"));
        verify(records).record(eq("user-2"), any());
    }

    @Test
    void evaluationAgentModeUsesEvaluationEntryAndNotConsoleChat() {
        IntelligentRetrievalService retrieval = mock(IntelligentRetrievalService.class);
        DbModelFactory modelFactory = mock(DbModelFactory.class);
        ChatStreamService chat = mock(ChatStreamService.class);
        RagAnswerRecordService records = mock(RagAnswerRecordService.class);

        when(retrieval.search("怎么报销", "user-5", 8)).thenReturn(List.of(HIT));
        when(chat.hasAgent("rag_agent")).thenReturn(true);
        when(chat.evaluate(eq("rag_agent"), any(), eq("eval-session"), eq("user-5")))
                .thenReturn(Flux.just(
                        ChatStreamEvent.run(
                                "rag_agent", "eval-session", "user-5", "run-eval", 1L),
                        ChatStreamEvent.delta("请先提交发票。[1]"),
                        ChatStreamEvent.done(ChatStreamEvent.STATUS_DONE, 12L)));

        RagAnswerServiceImpl service = new RagAnswerServiceImpl(
                retrieval, modelFactory, chat, records);
        RagAnswerResponse response = service.answerForEvaluation(
                new RagAnswerRequest(
                        "怎么报销", "AGENT", null, "rag_agent", 8, "eval-session"),
                "user-5");

        assertEquals("run-eval", response.runId());
        verify(chat).evaluate(eq("rag_agent"), any(), eq("eval-session"), eq("user-5"));
        verify(chat, never()).chat(any(), any(), any(), any());
    }

    @Test
    void agentModeRequiresAnExplicitAgentSelection() {
        IntelligentRetrievalService retrieval = mock(IntelligentRetrievalService.class);
        DbModelFactory modelFactory = mock(DbModelFactory.class);
        ChatStreamService chat = mock(ChatStreamService.class);
        RagAnswerRecordService records = mock(RagAnswerRecordService.class);
        when(retrieval.search("怎么报销", "user-3", 8)).thenReturn(List.of(HIT));

        RagAnswerServiceImpl service = new RagAnswerServiceImpl(
                retrieval, modelFactory, chat, records);

        assertThrows(ResponseStatusException.class, () -> service.answer(
                new RagAnswerRequest("怎么报销", "AGENT", null, null, 8, null),
                "user-3"));
    }
}
