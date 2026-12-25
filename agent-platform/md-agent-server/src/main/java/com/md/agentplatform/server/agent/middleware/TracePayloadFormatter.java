package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.util.JsonUtil;
import io.agentscope.core.message.Msg;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 将框架对象压成可落库、可展示、体积可控的摘要。 */
@SuppressWarnings("null")
final class TracePayloadFormatter {

    private final PlatformRuntimeProperties properties;

    TracePayloadFormatter(PlatformRuntimeProperties properties) {
        this.properties = properties;
    }

    Map<String, Object> describeMessages(List<Msg> messages) {
        List<Msg> msgs = messages == null ? List.of() : messages;
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("messageCount", msgs.size());
        List<String> described = new ArrayList<>(msgs.size());
        for (Msg msg : msgs) {
            described.add(describeMessage(msg));
        }
        summary.put("messages", described);
        return summary;
    }

    private String describeMessage(Msg msg) {
        if (msg == null) {
            return "<null>";
        }
        return "role=" + msg.getRole() + " name=" + msg.getName() + " id=" + shortId(msg.getId())
                + " text=\"" + digest(msg.getTextContent(), textChars()) + "\"";
    }

    List<String> syntheticReminderKinds(List<Msg> messages) {
        List<String> kinds = new ArrayList<>();
        if (messages == null) {
            return kinds;
        }
        for (Msg msg : messages) {
            Map<String, Object> metadata = msg == null ? null : msg.getMetadata();
            if (metadata == null) {
                continue;
            }
            Object flag = metadata.get(Msg.METADATA_SYNTHETIC);
            boolean synthetic = Boolean.TRUE.equals(flag)
                    || "true".equalsIgnoreCase(String.valueOf(flag));
            if (!synthetic) {
                continue;
            }
            Object kind = metadata.get(Msg.METADATA_REMINDER_KIND);
            kinds.add(kind instanceof String text && !text.isBlank() ? text : "synthetic");
        }
        return kinds;
    }

    static String describeOptions(GenerateOptions options) {
        if (options == null) {
            return "<null>";
        }
        return "model=" + options.getModelName()
                + " stream=" + options.getStream()
                + " temperature=" + options.getTemperature()
                + " topP=" + options.getTopP()
                + " maxTokens=" + options.getMaxTokens()
                + " maxCompletionTokens=" + options.getMaxCompletionTokens()
                + " reasoningEffort=" + options.getReasoningEffort()
                + " parallelToolCalls=" + options.getParallelToolCalls()
                + " toolChoice=" + options.getToolChoice();
    }

    static String toolNames(List<ToolSchema> tools) {
        if (tools == null || tools.isEmpty()) {
            return "[]";
        }
        return tools.stream()
                .map(ToolSchema::getName)
                .collect(Collectors.joining(", ", "[", "]"));
    }

    String digest(String text, int max) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.length() <= max
                ? flat : flat.substring(0, max) + "...(+" + (flat.length() - max) + ")";
    }

    String digestText(String text) {
        return digest(text, textChars());
    }

    String digestLabel(String text) {
        return digest(text, labelChars());
    }

    int textChars() {
        return properties == null || properties.getTrace() == null
                ? 4_000 : properties.getTrace().getTextChars();
    }

    int argsChars() {
        return properties == null || properties.getTrace() == null
                ? 1_000 : properties.getTrace().getArgsChars();
    }

    private int labelChars() {
        return properties == null || properties.getTrace() == null
                ? 120 : properties.getTrace().getLabelChars();
    }

    static String toJson(Map<String, Object> value) {
        if (value == null || value.isEmpty()) {
            return "{}";
        }
        try {
            return JsonUtil.stringify(value);
        } catch (RuntimeException error) {
            return String.valueOf(value);
        }
    }

    static String shortId(String id) {
        if (id == null) {
            return "null";
        }
        return id.length() <= 8 ? id : id.substring(0, 8);
    }
}
