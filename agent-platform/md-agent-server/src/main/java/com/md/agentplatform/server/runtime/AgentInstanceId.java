package com.md.agentplatform.server.runtime;

import com.md.agentplatform.server.config.AgentPlatformProperties;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.UUID;

/**
 * 当前应用进程的 owner 标识。
 *
 * <p>默认组合 hostname / pid / 随机后缀，保证同一服务重启后不会继承旧 owner 身份。
 * 多环境如果已经注入稳定实例编号，可直接配置 {@code agent-platform.instance-id}。
 */
@Component
public class AgentInstanceId {

    private final String value;

    public AgentInstanceId(AgentPlatformProperties properties) {
        String configured = properties.getInstanceId();
        if (configured != null && !configured.isBlank()) {
            this.value = configured.trim();
            return;
        }
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "unknown-host";
        }
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        this.value = host + "-" + ProcessHandle.current().pid() + "-" + suffix;
    }

    public String value() {
        return value;
    }
}
