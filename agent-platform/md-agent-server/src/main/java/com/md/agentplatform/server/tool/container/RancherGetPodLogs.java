package com.md.agentplatform.server.tool.container;

import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** Rancher 测试环境的 Pod 日志查询。 */
@Component
@PlatformTool
public class RancherGetPodLogs {

    private static final Logger log = LoggerFactory.getLogger(RancherGetPodLogs.class);
    private static final String TOOL = "rancher-get-pod-logs";
    private static final String POD_LOG_PATH = "/api/v1/namespaces/%s/pods/%s/log";

    private final RancherClient client;

    public RancherGetPodLogs(RancherClient client) {
        this.client = client;
    }

    @Tool(
            name = TOOL,
            description = """
                    通过 Rancher 查询测试环境指定 Pod（或其中某个容器）的日志。

                    仅用于配置了环境目录 rancher 分组的 Rancher 环境；UAT/生产的 Portal 环境继续使用
                    get-pod-logs。environment、pod 必填；container 在多容器 Pod 时必填；tailLines 默认
                    300；timestamps 默认 true；namespace 固定取 rancher.namespace。返回日志纯文本。
                    """,
            readOnly = true)
    public String getPodLogs(
            @ToolParam(name = "environment", description = "Rancher 环境名（必填），如 cameroon-test", required = true)
            String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "pod", description = "Pod 名称（必填）", required = true)
            String pod,
            @ToolParam(name = "container", description = "容器名；多容器 Pod 必填", required = false)
            String container,
            @ToolParam(name = "tailLines", description = "日志尾部行数，默认 300", required = false)
            String tailLines,
            @ToolParam(name = "timestamps", description = "是否带时间戳，默认 true", required = false)
            String timestamps) {
        log.info("{} called, environment:{}, pod:{}, container:{}, tailLines:{}, timestamps:{}",
                TOOL, environment, pod, container, tailLines, timestamps);
        if (environment == null || environment.isBlank()) {
            return "[" + TOOL + "] 参数缺失: environment 必填";
        }
        if (pod == null || pod.isBlank()) {
            return "[" + TOOL + "] 参数缺失: pod 必填";
        }
        try {
            String namespace = client.namespace(environment);
            Map<String, String> query = new LinkedHashMap<>();
            query.put("tailLines", valueOrDefault(tailLines, "300"));
            query.put("timestamps", valueOrDefault(timestamps, "true"));
            if (container != null && !container.isBlank()) {
                query.put("container", container.trim());
            }
            String path = String.format(POD_LOG_PATH, RancherClient.segment(namespace),
                    RancherClient.segment(pod));
            String body = client.getText(environment, path, query);
            return RancherToolFormatter.log(TOOL, body, pod.trim(), container);
        } catch (RuntimeException e) {
            log.warn("{} failed, environment:{}, pod:{}, container:{}, error:{}",
                    TOOL, environment, pod, container, RancherClient.errorMessage(e));
            return "[" + TOOL + "] " + RancherClient.errorMessage(e);
        }
    }

    private static String valueOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
