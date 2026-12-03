package com.md.dataplatform.server.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Magic API 返回体解析。
 *
 * <p>Magic API 的响应被包了几层（实测形如 {@code data.data.data.list}），而且包装层数
 * 在网关/代理版本之间变过。因此这里**按候选路径逐个探测**，而不是硬编码一条路径：
 * 探测到数组就返回，全都探不到就抛 {@link MagicPayloadException} 并带上原始返回体前缀，
 * 让人一眼看出上游换结构了。
 *
 * <p>注意：magic-api 自身的成功码是 {@code code=1}（不是 0），所以**不能用 code 判成败**。
 * 判据只有一个：能不能找到数据数组。
 */
public final class MagicResponseParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 候选路径，从最深的开始探（已知结构优先，命中即返回）。 */
    private static final List<List<String>> LIST_PATHS = List.of(
            List.of("data", "data", "data", "list"),
            List.of("data", "data", "list"),
            List.of("data", "list"),
            List.of("data", "data", "records"),
            List.of("data", "records"),
            List.of("data", "rows"),
            List.of("data", "data"),
            List.of("data"),
            List.of("list"),
            List.of("rows"),
            List.of("records"));

    /** 候选 total 路径。 */
    private static final List<List<String>> TOTAL_PATHS = List.of(
            List.of("data", "data", "total"),
            List.of("data", "total"),
            List.of("total"),
            List.of("data", "data", "data", "total"));

    private MagicResponseParser() {
    }

    /** 解析返回体；找不到数据数组时抛异常。 */
    public static MagicQueryResult parse(String body) {
        if (body == null || body.isBlank()) {
            throw new MagicPayloadException("Magic API 返回空响应体");
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(body);
        } catch (Exception e) {
            throw new MagicPayloadException("Magic API 返回体不是合法 JSON，前缀: " + prefix(body)
                    + "，原因: " + e.getMessage());
        }

        JsonNode array = null;
        for (List<String> path : LIST_PATHS) {
            JsonNode node = at(root, path);
            if (node != null && node.isArray()) {
                array = node;
                break;
            }
        }
        if (array == null) {
            throw new MagicPayloadException("Magic API 返回体中找不到数据数组（已探测路径: "
                    + LIST_PATHS.stream().map(p -> String.join(".", p)).toList()
                    + "），返回体前缀: " + prefix(body));
        }

        List<Map<String, Object>> rows = new ArrayList<>(array.size());
        for (JsonNode item : array) {
            if (!item.isObject()) {
                throw new MagicPayloadException("Magic API 数据数组中出现非对象元素: " + prefix(item.toString()));
            }
            Map<String, Object> row = new LinkedHashMap<>();
            for (Iterator<Map.Entry<String, JsonNode>> it = item.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> field = it.next();
                row.put(field.getKey(), toJavaValue(field.getValue()));
            }
            rows.add(row);
        }

        return new MagicQueryResult(rows, readTotal(root), prefix(body));
    }

    private static JsonNode at(JsonNode root, List<String> path) {
        JsonNode node = root;
        for (String segment : path) {
            if (node == null || !node.isObject()) {
                return null;
            }
            node = node.get(segment);
        }
        return node;
    }

    private static Integer readTotal(JsonNode root) {
        for (List<String> path : TOTAL_PATHS) {
            JsonNode node = at(root, path);
            if (node != null && node.isNumber()) {
                return node.asInt();
            }
        }
        return null;
    }

    private static Object toJavaValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isIntegralNumber()) {
            return node.asLong();
        }
        if (node.isFloatingPointNumber()) {
            return node.asDouble();
        }
        return node.toString();
    }

    private static String prefix(String text) {
        if (text == null) {
            return "(null)";
        }
        String compact = text.replaceAll("\\s+", " ").trim();
        return compact.length() > 600 ? compact.substring(0, 600) + "..." : compact;
    }
}
