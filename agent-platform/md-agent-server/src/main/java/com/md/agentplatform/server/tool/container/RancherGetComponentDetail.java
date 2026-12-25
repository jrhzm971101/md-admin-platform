package com.md.agentplatform.server.tool.container;

import com.fasterxml.jackson.databind.JsonNode;
import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Rancher 测试环境的单组件详情查询。 */
@Component
@PlatformTool
public class RancherGetComponentDetail {

    private static final Logger log = LoggerFactory.getLogger(RancherGetComponentDetail.class);
    private static final String TOOL = "rancher-get-component-detail";

    private final RancherClient client;

    public RancherGetComponentDetail(RancherClient client) {
        this.client = client;
    }

    @Tool(
            name = TOOL,
            description = """
                    通过 Rancher 按名称查询测试环境指定命名空间下单个计算组件的详情。

                    仅用于配置了环境目录 rancher 分组的 Rancher 环境；UAT/生产的 Portal 环境继续使用
                    get-component-detail。environment 必填；name 是资源 metadata.name；resource 默认
                    deployment，可选 deployment / statefulset / daemonset / replicaset / pod / job /
                    cronjob / replicationcontroller。namespace 固定取 rancher.namespace。
                    """,
            readOnly = true)
    public String getComponentDetail(
            @ToolParam(name = "environment", description = "Rancher 环境名（必填），如 cameroon-test", required = true)
            String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "name", description = "组件名（必填），即 metadata.name", required = true)
            String name,
            @ToolParam(name = "resource", description = "计算组件类型，默认 deployment", required = false)
            String resource) {
        log.info("{} called, environment:{}, name:{}, resource:{}", TOOL, environment, name, resource);
        if (environment == null || environment.isBlank()) {
            return "[" + TOOL + "] 参数缺失: environment 必填";
        }
        if (name == null || name.isBlank()) {
            return "[" + TOOL + "] 参数缺失: name 必填";
        }
        String resourceValue = valueOrDefault(resource, "deployment").toLowerCase(Locale.ROOT);
        ComputeComponent component = ComputeComponent.fromValue(resourceValue);
        if (component == null) {
            return "[" + TOOL + "] 不支持的计算组件类型: " + resource
                    + "，可选: " + ComputeComponent.supportedValues();
        }
        try {
            String namespace = client.namespace(environment);
            Map<String, String> query = new LinkedHashMap<>();
            query.put("fieldSelector", "metadata.name=" + name.trim());
            JsonNode root = client.getJson(environment,
                    String.format(component.pathTemplate, RancherClient.segment(namespace)), query);
            return RancherToolFormatter.detail(TOOL, root, name.trim(), component);
        } catch (RuntimeException e) {
            log.warn("{} failed, environment:{}, name:{}, resource:{}, error:{}",
                    TOOL, environment, name, component.value, RancherClient.errorMessage(e));
            return "[" + TOOL + "] " + RancherClient.errorMessage(e);
        }
    }

    private static String valueOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
