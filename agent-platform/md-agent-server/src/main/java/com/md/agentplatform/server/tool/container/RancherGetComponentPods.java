package com.md.agentplatform.server.tool.container;

import com.fasterxml.jackson.databind.JsonNode;
import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** Rancher 测试环境的组件 Pod 查询。 */
@Component
@PlatformTool
public class RancherGetComponentPods {

    private static final Logger log = LoggerFactory.getLogger(RancherGetComponentPods.class);
    private static final String TOOL = "rancher-get-component-pods";
    private static final String PODS_PATH = "/api/v1/namespaces/%s/pods";

    private final RancherClient client;

    public RancherGetComponentPods(RancherClient client) {
        this.client = client;
    }

    @Tool(
            name = TOOL,
            description = """
                    通过 Rancher 按 labelSelector app={component} 查询测试环境中组件对应的 Pod 列表。

                    仅用于配置了环境目录 rancher 分组的 Rancher 环境；UAT/生产的 Portal 环境继续使用
                    get-component-pods。environment、component 必填；limit 默认 20；namespace 固定取
                    rancher.namespace。返回 Pod 名称、IP、状态、节点、容器就绪/重启和启动时间。
                    """,
            readOnly = true)
    public String listPodsByComponent(
            @ToolParam(name = "environment", description = "Rancher 环境名（必填），如 cameroon-test", required = true)
            String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "component", description = "组件名（必填），即 labelSelector 中 app 的值", required = true)
            String component,
            @ToolParam(name = "limit", description = "返回条数上限，默认 20", required = false)
            String limit) {
        log.info("{} called, environment:{}, component:{}, limit:{}", TOOL, environment, component, limit);
        if (environment == null || environment.isBlank()) {
            return "[" + TOOL + "] 参数缺失: environment 必填";
        }
        if (component == null || component.isBlank()) {
            return "[" + TOOL + "] 参数缺失: component 必填";
        }
        try {
            String namespace = client.namespace(environment);
            Map<String, String> query = new LinkedHashMap<>();
            query.put("limit", valueOrDefault(limit, "20"));
            query.put("labelSelector", "app=" + component.trim());
            query.put("field", "status.podIP,metadata.name");
            JsonNode root = client.getJson(environment,
                    String.format(PODS_PATH, RancherClient.segment(namespace)), query);
            return RancherToolFormatter.pods(TOOL, root, component.trim());
        } catch (RuntimeException e) {
            log.warn("{} failed, environment:{}, component:{}, error:{}",
                    TOOL, environment, component, RancherClient.errorMessage(e));
            return "[" + TOOL + "] " + RancherClient.errorMessage(e);
        }
    }

    private static String valueOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
