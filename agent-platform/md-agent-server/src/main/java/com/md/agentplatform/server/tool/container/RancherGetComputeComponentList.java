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

/** Rancher 测试环境的工作负载列表查询；连接参数只取环境目录 rancher 分组。 */
@Component
@PlatformTool
public class RancherGetComputeComponentList {

    private static final Logger log = LoggerFactory.getLogger(RancherGetComputeComponentList.class);
    private static final String TOOL = "rancher-get-compute-component-list";

    private final RancherClient client;

    public RancherGetComputeComponentList(RancherClient client) {
        this.client = client;
    }

    @Tool(
            name = TOOL,
            description = """
                    通过 Rancher 查询测试环境指定命名空间下的计算组件列表，并汇总镜像、副本与状态。

                    仅用于配置了环境目录 rancher 分组的 Rancher 环境；UAT/生产的 Portal 环境继续使用
                    get-compute-component-list。本工具不读取 k8s.* 配置，也不会自动回退到 Portal。

                    resource 可选: deployment（默认）/ statefulset / daemonset / replicaset / pod /
                    job / cronjob / replicationcontroller。environment 必填，如 cameroon-test；
                    namespace 固定取 rancher.namespace，不能由模型覆盖；limit 默认 20。
                    """,
            readOnly = true)
    public String listComputeComponents(
            @ToolParam(name = "environment", description = "Rancher 环境名（必填），如 cameroon-test", required = true)
            String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "resource", description = "计算组件类型，默认 deployment", required = false)
            String resource,
            @ToolParam(name = "limit", description = "返回条数上限，默认 20", required = false)
            String limit) {
        log.info("{} called, environment:{}, resource:{}, limit:{}", TOOL, environment, resource, limit);
        if (environment == null || environment.isBlank()) {
            return "[" + TOOL + "] 参数缺失: environment 必填";
        }
        String resourceValue = valueOrDefault(resource, "deployment").toLowerCase(Locale.ROOT);
        ComputeComponent component = ComputeComponent.fromValue(resourceValue);
        if (component == null) {
            return "[" + TOOL + "] 不支持的计算组件名称: " + resource
                    + "，可选: " + ComputeComponent.supportedValues();
        }
        try {
            String namespace = client.namespace(environment);
            Map<String, String> query = new LinkedHashMap<>();
            query.put("limit", valueOrDefault(limit, "20"));
            JsonNode root = client.getJson(environment,
                    String.format(component.pathTemplate, RancherClient.segment(namespace)), query);
            return RancherToolFormatter.collection(TOOL, root, component);
        } catch (RuntimeException e) {
            log.warn("{} failed, environment:{}, resource:{}, error:{}",
                    TOOL, environment, component.value, RancherClient.errorMessage(e));
            return "[" + TOOL + "] " + RancherClient.errorMessage(e);
        }
    }

    private static String valueOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
