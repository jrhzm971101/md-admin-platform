package com.md.agentplatform.server.tool.container.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/** 镜像工具统一的 JSON 返回格式，成功和失败都可由模型稳定解析。 */
public final class ImageToolJson {

    static final ObjectMapper JSON = new ObjectMapper();

    private ImageToolJson() {
    }

    public static ObjectNode success(String tool, String environment) {
        ObjectNode result = JSON.createObjectNode();
        result.put("success", true);
        result.put("tool", tool);
        result.put("environment", environment == null ? "" : environment.trim());
        return result;
    }

    public static String failure(String tool, Throwable error) {
        ObjectNode result = JSON.createObjectNode();
        result.put("success", false);
        result.put("tool", tool);
        String message = error == null ? "" : error.getMessage();
        result.put("error", message == null || message.isBlank() ? "未知错误" : message);
        return result.toString();
    }

    static int page(String raw) {
        if (raw == null || raw.isBlank()) {
            return 1;
        }
        try {
            int page = Integer.parseInt(raw.trim());
            if (page < 1) {
                throw new NumberFormatException("not positive");
            }
            return page;
        } catch (NumberFormatException e) {
            throw new ImageToolException("page 必须是大于等于 1 的整数");
        }
    }

    public static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new ImageToolException(name + " 必填");
        }
        return value.trim();
    }

    static ObjectNode pagination(int page, int pageSize, int totalItems, boolean hasMore) {
        return JSON.createObjectNode()
                .put("page", page)
                .put("pageSize", pageSize)
                .put("totalItems", totalItems)
                .put("hasMore", hasMore);
    }

    static ArrayNode strings(List<String> values) {
        ArrayNode array = JSON.createArrayNode();
        values.forEach(array::add);
        return array;
    }
}
