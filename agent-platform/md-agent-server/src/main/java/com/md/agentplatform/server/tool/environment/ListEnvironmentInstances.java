package com.md.agentplatform.server.tool.environment;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.environment.EnvironmentCatalog;
import com.md.agentplatform.server.util.JsonUtil;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 环境与分组实例发现工具。
 *
 * <p>多实例分组下，Agent 必须先知道环境实际绑定了哪些 instance 编码及展示名，再选择调用参数，
 * 不能从排序、环境名或展示名里猜。只返回安全元数据，不返回连接地址、用户名、密码或 token。
 */
@Component
@PlatformTool
public class ListEnvironmentInstances {

    private static final String TOOL = "list-environment-instances";

    @Autowired
    private EnvironmentCatalog environmentCatalog;

    @Tool(
            name = "list-environment-instances",
            description = """
                    查询环境实际绑定的分组实例清单（只读、无凭据）。当环境类工具需要选择 instance 时，
                    先调用本工具确认环境、分组、实例编码与展示名。

                    参数说明:
                    - environment: 环境名（选填），如 ghana-test；不填返回全部环境
                    - group: 分组编码（选填），如 nacos、k8s、rancher、gitlab、rabbitmq、mysql、grafana；
                      不填返回该环境下全部已绑定分组

                    返回 JSON:
                    environments[].environment / displayName / groups[].group / groupDisplayName /
                    instanceSelectionRequired / defaultInstance / instances[].instance /
                    instanceDisplayName / defaultInstance

                    规则:
                    - 某分组只有一个实例，或存在 default 实例时，instanceSelectionRequired=false，可省略 instance
                    - 某分组有多个实例且没有 default 时，instanceSelectionRequired=true，调用环境类工具必须带
                      instance=<instances[].instance>
                    - 多实例之间不会自动回退或按顺序猜测；展示名只用于帮助用户确认，工具参数传 instance 编码
                    - 返回结果不包含任何 url / username / password / token
                    """
    )
    public String list(
            @ToolParam(name = "environment", description = "环境名（选填），如 ghana-test；不填返回全部环境") String environment,
            @ToolParam(name = "group", description = "分组编码（选填），如 nacos、k8s、rancher、gitlab、mysql") String group
    ) {
        try {
            List<EnvironmentCatalog.BoundInstanceView> rows =
                    environmentCatalog.listBoundInstances(environment, group);

            Map<String, ObjectNode> envNodes = new LinkedHashMap<>();
            Map<String, Map<String, ObjectNode>> groupNodes = new LinkedHashMap<>();
            for (EnvironmentCatalog.BoundInstanceView row : rows) {
                ObjectNode envNode = envNodes.computeIfAbsent(row.environment(), key -> {
                    ObjectNode node = JsonUtil.newObject();
                    node.put("environment", row.environment());
                    node.put("displayName", row.environmentDisplayName());
                    node.putArray("groups");
                    return node;
                });
                ObjectNode groupNode = groupNodes
                        .computeIfAbsent(row.environment(), key -> new LinkedHashMap<>())
                        .computeIfAbsent(row.group(), key -> {
                            ObjectNode node = JsonUtil.newObject();
                            node.put("group", row.group());
                            node.put("groupDisplayName", row.groupDisplayName());
                            node.putArray("instances");
                            ((ArrayNode) envNode.path("groups")).add(node);
                            return node;
                        });
                ObjectNode instanceNode = ((ArrayNode) groupNode.path("instances")).addObject();
                instanceNode.put("instance", row.instance());
                instanceNode.put("instanceDisplayName", row.instanceDisplayName());
                instanceNode.put("defaultInstance", row.defaultInstance());
            }

            for (Map.Entry<String, ObjectNode> envEntry : envNodes.entrySet()) {
                for (ObjectNode groupNode : groupNodes.get(envEntry.getKey()).values()) {
                    ArrayNode instances = (ArrayNode) groupNode.path("instances");
                    List<String> codes = new ArrayList<>();
                    String defaultInstance = null;
                    for (var instance : instances) {
                        String code = instance.path("instance").asText("");
                        codes.add(code);
                        if (instance.path("defaultInstance").asBoolean(false)) {
                            defaultInstance = code;
                        }
                    }
                    boolean selectionRequired = codes.size() > 1 && defaultInstance == null;
                    groupNode.put("instanceSelectionRequired", selectionRequired);
                    if (defaultInstance != null) {
                        groupNode.put("defaultInstance", defaultInstance);
                    }
                }
            }

            ObjectNode result = JsonUtil.newObject();
            result.put("success", true);
            result.put("count", rows.size());
            ArrayNode environments = result.putArray("environments");
            envNodes.values().forEach(environments::add);
            return JsonUtil.stringify(result);
        } catch (IllegalArgumentException error) {
            return "[" + TOOL + "] " + error.getMessage();
        } catch (Exception error) {
            return "[" + TOOL + "] 查询异常: " + error.getMessage();
        }
    }
}
