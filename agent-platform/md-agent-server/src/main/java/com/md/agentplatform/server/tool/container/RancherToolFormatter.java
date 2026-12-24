package com.md.agentplatform.server.tool.container;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** 把 Rancher 集群代理返回的标准 Kubernetes 对象整理成模型可读文本。 */
final class RancherToolFormatter {

    private static final ObjectMapper JSON = new ObjectMapper();

    private RancherToolFormatter() {
    }

    static String collection(String tool, JsonNode root, ComputeComponent component) {
        JsonNode items = root.path("items");
        if (!items.isArray() || items.isEmpty()) {
            return "[" + tool + "] 命名空间下无 " + component.displayName;
        }
        StringBuilder out = new StringBuilder();
        out.append('[').append(tool).append("] 共 ").append(items.size())
                .append(" 个 ").append(component.displayName).append(":\n");
        for (JsonNode item : items) {
            out.append(ComputeComponentFormatter.formatItem(item, component));
        }
        return out.toString();
    }

    static String detail(String tool, JsonNode root, String name, ComputeComponent component) {
        JsonNode items = root.path("items");
        if (!items.isArray() || items.isEmpty()) {
            return "[" + tool + "] 未找到组件 " + name + "（" + component.displayName + "）";
        }
        StringBuilder out = new StringBuilder();
        out.append('[').append(tool).append("] 组件 ").append(name)
                .append("（").append(component.displayName).append("）详情:\n");
        for (JsonNode item : items) {
            out.append(ComputeComponentFormatter.formatItem(item, component));
        }
        return out.toString();
    }

    static String pods(String tool, JsonNode root, String component) {
        JsonNode items = root.path("items");
        if (!items.isArray() || items.isEmpty()) {
            return "[" + tool + "] 组件 " + component + " 无 Pod";
        }
        StringBuilder out = new StringBuilder();
        out.append('[').append(tool).append("] 组件 ").append(component)
                .append(" 共 ").append(items.size()).append(" 个 Pod:\n");
        for (JsonNode pod : items) {
            appendPod(out, pod);
        }
        return out.toString();
    }

    static String log(String tool, String responseBody, String pod, String container) {
        if (responseBody != null && responseBody.startsWith("{")) {
            try {
                JsonNode root = JSON.readTree(responseBody);
                if ("Status".equals(root.path("kind").asText())) {
                    return "[" + tool + "] API 错误 (" + root.path("code").asText() + "): "
                            + root.path("message").asText();
                }
            } catch (Exception ignore) {
                // 部分应用日志本身以 { 开头，不是 JSON 时按纯文本处理。
            }
        }
        if (responseBody == null || responseBody.isBlank()) {
            return "[" + tool + "] " + pod + " 暂无日志";
        }
        String label = pod + (container != null && !container.isBlank()
                ? " (" + container.trim() + ")" : "");
        return "[" + tool + "] " + label + " 日志:\n" + responseBody;
    }

    private static void appendPod(StringBuilder out, JsonNode pod) {
        JsonNode metadata = pod.path("metadata");
        JsonNode spec = pod.path("spec");
        JsonNode status = pod.path("status");
        String name = metadata.path("name").asText("");
        String podIp = status.path("podIP").asText("");
        String phase = status.path("phase").asText("");
        String node = spec.path("nodeName").asText("");
        String startTime = status.path("startTime").asText("");

        out.append("\n---\n");
        out.append("名称: ").append(name).append("\n");
        out.append("IP: ").append(blankAs(podIp, "-")).append("\n");
        out.append("状态: ").append(blankAs(phase, "Unknown")).append("\n");
        if (!node.isBlank()) {
            out.append("节点: ").append(node).append("\n");
        }
        JsonNode statuses = status.path("containerStatuses");
        if (statuses.isArray() && !statuses.isEmpty()) {
            int ready = 0;
            int restarts = 0;
            for (JsonNode item : statuses) {
                if (item.path("ready").asBoolean(false)) {
                    ready++;
                }
                restarts += item.path("restartCount").asInt(0);
            }
            out.append("容器: 就绪 ").append(ready).append(" / ").append(statuses.size())
                    .append("，重启 ").append(restarts).append("\n");
        }
        if (!startTime.isBlank()) {
            out.append("启动时间: ").append(startTime).append("\n");
        }
    }

    private static String blankAs(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
