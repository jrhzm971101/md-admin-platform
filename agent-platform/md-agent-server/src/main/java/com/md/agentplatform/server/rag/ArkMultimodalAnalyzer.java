package com.md.agentplatform.server.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.server.config.RagMultimodalProperties;
import com.volcengine.ark.runtime.model.completion.chat.ChatCompletionContentPart;
import com.volcengine.ark.runtime.model.completion.chat.ChatCompletionRequest;
import com.volcengine.ark.runtime.model.completion.chat.ChatCompletionResult;
import com.volcengine.ark.runtime.model.completion.chat.ChatMessage;
import com.volcengine.ark.runtime.model.completion.chat.ChatMessageRole;
import com.volcengine.ark.runtime.service.ArkService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 基于 ArkService 原生多模态 Chat Completions 的视觉解析器。
 *
 * <p>图片使用 {@code image_url}，视频使用 {@code video_url + fps}。视频由 Ark 服务端
 * 解码和采样，不再依赖本机 FFmpeg；这里只传 TOS 的短期签名地址，不把视频二进制读入 JVM。
 */
@Component
public class ArkMultimodalAnalyzer implements RagVisualAnalyzer, RagVideoAnalyzer {

    private static final String IMAGE_PROMPT = """
            你是企业知识库的视觉解析器。请同时完成两件事：
            1. 用中文准确描述图片中与业务、流程、数据、图表或界面有关的信息；
            2. 完整提取图片中可读的文字，保持关键数字、字段名和表格关系。
            只返回 JSON：{"caption":"...","ocrText":"..."}。
            不得猜测看不清的文字；没有文字时 ocrText 返回空字符串。
            """;

    private static final String VIDEO_PROMPT = """
            你是企业知识库的视频解析器。请基于完整视频完成：
            1. 用中文概括视频主题、关键动作和结论；
            2. 按时间顺序提取关键事件，每条给出 HH:mm:ss 格式的 start_time、end_time 和 event；
            3. 提取画面中清晰可见的文字、字幕和界面字段，写入 ocrText。
            只返回 JSON：
            {"caption":"...","timeline":[{"start_time":"00:00:00","end_time":"00:00:10","event":"..."}],"ocrText":"..."}
            看不清或无法确认的内容不要猜测。
            """;

    private final ArkService arkService;
    private final RagMultimodalProperties properties;
    private final ObjectMapper objectMapper;

    public ArkMultimodalAnalyzer(
            @Qualifier("ragVisionArkService") ArkService arkService,
            RagMultimodalProperties properties,
            ObjectMapper objectMapper) {
        this.arkService = arkService;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public RagVisualAnalysis analyze(String signedImageUrl, String context) {
        if (!properties.isEnabled()) {
            return new RagVisualAnalysis("", "");
        }
        String content = request(
                IMAGE_PROMPT,
                context,
                ChatCompletionContentPart.builder()
                        .type("image_url")
                        .imageUrl(new ChatCompletionContentPart
                                .ChatCompletionContentPartImageURL(signedImageUrl, "high"))
                        .build());
        JsonNode json = parseJson(content);
        return new RagVisualAnalysis(
                json == null ? content : json.path("caption").asText(content),
                json == null ? "" : json.path("ocrText").asText(""));
    }

    @Override
    public RagVideoAnalysis analyzeVideo(String signedVideoUrl, String context) {
        if (!properties.isEnabled()) {
            return new RagVideoAnalysis("", "", "");
        }
        String content = request(
                VIDEO_PROMPT,
                context,
                ChatCompletionContentPart.builder()
                        .type("video_url")
                        .videoUrl(new ChatCompletionContentPart
                                .ChatCompletionContentPartVideoURL(
                                signedVideoUrl,
                                Math.max(0.1, properties.getVideoFps())))
                        .build());
        JsonNode json = parseJson(content);
        if (json == null) {
            return new RagVideoAnalysis(content, "", "");
        }
        String timeline = "";
        JsonNode rows = json.path("timeline");
        if (rows.isArray()) {
            List<String> lines = new ArrayList<>();
            for (JsonNode row : rows) {
                String start = row.path("start_time").asText("").trim();
                String end = row.path("end_time").asText("").trim();
                String event = row.path("event").asText("").trim();
                if (!event.isEmpty()) {
                    lines.add((start.isEmpty() ? "--:--:--" : start)
                            + (end.isEmpty() ? "" : " - " + end)
                            + " " + event);
                }
            }
            timeline = String.join("\n", lines);
        }
        return new RagVideoAnalysis(
                json.path("caption").asText(""),
                timeline,
                json.path("ocrText").asText(""));
    }

    private String request(
            String systemPrompt,
            String context,
            ChatCompletionContentPart mediaPart) {
        String model = properties.getVisionModel();
        if (model == null || model.isBlank()) {
            throw new IllegalStateException(
                    "未配置 rag.multimodal.vision-model，无法执行视觉理解");
        }
        String userPrompt = (context == null || context.isBlank()
                ? ""
                : "资料上下文：" + context.trim() + "\n")
                + systemPrompt;
        List<ChatCompletionContentPart> parts = List.of(
                mediaPart,
                ChatCompletionContentPart.builder()
                        .type("text")
                        .text(userPrompt)
                        .build());
        ChatMessage message = ChatMessage.builder()
                .role(ChatMessageRole.USER)
                .multiContent(parts)
                .build();
        ChatCompletionRequest request = ChatCompletionRequest.builder()
                .model(model.trim())
                .messages(List.of(message))
                .maxTokens(Math.max(256, properties.getVisionMaxTokens()))
                .temperature(0.0)
                .build();
        ChatCompletionResult result;
        try {
            result = arkService.createChatCompletion(request);
        } catch (RuntimeException error) {
            throw new IllegalStateException(
                    "Ark 多模态理解失败: " + safeMessage(error), error);
        }
        if (result == null || result.getChoices() == null || result.getChoices().isEmpty()) {
            return "";
        }
        ChatMessage response = result.getChoices().getFirst().getMessage();
        if (response == null) {
            return "";
        }
        Object content = response.getContent();
        return content instanceof String text
                ? text.trim()
                : response.stringContent() == null ? "" : response.stringContent().trim();
    }

    private JsonNode parseJson(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String normalized = content.trim();
        if (normalized.startsWith("```")) {
            int firstLine = normalized.indexOf('\n');
            int lastFence = normalized.lastIndexOf("```");
            if (firstLine >= 0 && lastFence > firstLine) {
                normalized = normalized.substring(firstLine + 1, lastFence).trim();
            }
        }
        try {
            int start = normalized.indexOf('{');
            int end = normalized.lastIndexOf('}');
            if (start >= 0 && end > start) {
                return objectMapper.readTree(normalized.substring(start, end + 1));
            }
        } catch (Exception ignored) {
            // 非 JSON 输出仍作为 caption 保留，不丢弃已返回的视觉信息。
        }
        return null;
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank()
                ? error.getClass().getSimpleName()
                : message;
    }
}
