package com.md.agentplatform.server.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.server.config.RagMultimodalProperties;
import com.volcengine.ark.runtime.model.completion.chat.ChatCompletionChoice;
import com.volcengine.ark.runtime.model.completion.chat.ChatCompletionRequest;
import com.volcengine.ark.runtime.model.completion.chat.ChatCompletionResult;
import com.volcengine.ark.runtime.model.completion.chat.ChatMessage;
import com.volcengine.ark.runtime.service.ArkService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ArkMultimodalAnalyzerTest {

    @Test
    void videoIsSentToArkAsNativeVideoUrlWithFps() {
        ArkService service = mock(ArkService.class);
        RagMultimodalProperties properties = new RagMultimodalProperties();
        properties.setVideoFps(0.5);
        when(service.createChatCompletion(any())).thenReturn(result(
                "{\"caption\":\"审批流程演示\","
                        + "\"timeline\":[{\"start_time\":\"00:00:00\","
                        + "\"end_time\":\"00:00:10\",\"event\":\"打开审批页面\"}],"
                        + "\"ocrText\":\"提交申请\"}"));
        ArkMultimodalAnalyzer analyzer =
                new ArkMultimodalAnalyzer(service, properties, new ObjectMapper());

        RagVideoAnalyzer.RagVideoAnalysis result =
                analyzer.analyzeVideo("https://tos.example/signed.mp4", "流程视频");

        ArgumentCaptor<ChatCompletionRequest> request =
                ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(service).createChatCompletion(request.capture());
        var media = request.getValue().getMessages().getFirst()
                .multiContent().stream()
                .filter(part -> "video_url".equals(part.getType()))
                .findFirst()
                .orElseThrow();
        assertEquals("https://tos.example/signed.mp4", media.getVideoUrl().getUrl());
        assertEquals(0.5, media.getVideoUrl().getFps());
        assertEquals("审批流程演示", result.caption());
        assertTrue(result.timeline().contains("打开审批页面"));
        assertEquals("提交申请", result.ocrText());
    }

    @Test
    void imageIsSentToArkAsImageUrl() {
        ArkService service = mock(ArkService.class);
        when(service.createChatCompletion(any())).thenReturn(result(
                "{\"caption\":\"报销流程图\",\"ocrText\":\"财务复核\"}"));
        ArkMultimodalAnalyzer analyzer = new ArkMultimodalAnalyzer(
                service,
                new RagMultimodalProperties(),
                new ObjectMapper());

        RagVisualAnalyzer.RagVisualAnalysis result =
                analyzer.analyze("https://tos.example/signed.png", "报销图片");

        ArgumentCaptor<ChatCompletionRequest> request =
                ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(service).createChatCompletion(request.capture());
        var media = request.getValue().getMessages().getFirst()
                .multiContent().stream()
                .filter(part -> "image_url".equals(part.getType()))
                .findFirst()
                .orElseThrow();
        assertEquals("https://tos.example/signed.png", media.getImageUrl().getUrl());
        assertEquals("报销流程图", result.caption());
        assertEquals("财务复核", result.ocrText());
    }

    private static ChatCompletionResult result(String content) {
        ChatMessage message = new ChatMessage();
        message.setContent(content);
        ChatCompletionChoice choice = new ChatCompletionChoice();
        choice.setMessage(message);
        ChatCompletionResult result = new ChatCompletionResult();
        result.setChoices(List.of(choice));
        return result;
    }
}
