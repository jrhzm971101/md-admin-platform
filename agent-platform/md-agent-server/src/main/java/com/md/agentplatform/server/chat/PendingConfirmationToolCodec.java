package com.md.agentplatform.server.chat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ToolCallState;
import io.agentscope.core.message.ToolUseBlock;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 工具调用 JSON 编解码；数据库里只存服务端不可篡改的参数快照。 */
@Component
public class PendingConfirmationToolCodec {

    private static final TypeReference<List<Map<String, Object>>> LIST_TYPE =
            new TypeReference<>() {
            };
    private static final TypeReference<List<ToolConfirmationDecision>> DECISIONS_TYPE =
            new TypeReference<>() {
            };

    private final ObjectMapper objectMapper;

    public PendingConfirmationToolCodec(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String encode(List<ToolUseBlock> toolCalls) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ToolUseBlock tool : toolCalls) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", tool.getId());
            row.put("name", tool.getName());
            row.put("input", tool.getInput());
            row.put("content", tool.getContent());
            row.put("metadata", tool.getMetadata());
            row.put("state", tool.getState() == null ? null : tool.getState().name());
            rows.add(row);
        }
        try {
            return objectMapper.writeValueAsString(rows);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("工具调用快照序列化失败", e);
        }
    }

    @SuppressWarnings("unchecked")
    public List<ToolUseBlock> decode(String json) {
        try {
            List<Map<String, Object>> rows = objectMapper.readValue(json, LIST_TYPE);
            List<ToolUseBlock> result = new ArrayList<>(rows.size());
            for (Map<String, Object> row : rows) {
                String stateText = text(row.get("state"));
                ToolCallState state = stateText == null ? null : ToolCallState.valueOf(stateText);
                result.add(new ToolUseBlock(
                        text(row.get("id")),
                        text(row.get("name")),
                        row.get("input") instanceof Map<?, ?> input
                                ? (Map<String, Object>) input : Map.of(),
                        text(row.get("content")),
                        row.get("metadata") instanceof Map<?, ?> metadata
                                ? (Map<String, Object>) metadata : Map.of(),
                        state));
            }
            return List.copyOf(result);
        } catch (Exception e) {
            throw new IllegalStateException("工具调用快照反序列化失败", e);
        }
    }

    public String encodeDecisions(List<ToolConfirmationDecision> decisions) {
        try {
            return objectMapper.writeValueAsString(decisions == null ? List.of() : decisions);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("工具审批决定序列化失败", e);
        }
    }

    public List<ToolConfirmationDecision> decodeDecisions(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return List.copyOf(objectMapper.readValue(json, DECISIONS_TYPE));
        } catch (Exception e) {
            throw new IllegalStateException("工具审批决定反序列化失败", e);
        }
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
