package com.md.agentplatform.server.channel;

import java.util.List;

/**
 * 暴露给 Agent 选择渠道的安全视图。
 *
 * <p>只包含展示与选择所需的信息，不包含凭据、绑定规则等控制面内部数据。
 */
public record AgentChannelView(
        String channelId,
        String displayName,
        String description,
        String channelType,
        String typeLabel,
        String availability,
        List<String> supportedMsgTypes) {

    public static final String AVAILABILITY_READY = "ready";
    public static final String AVAILABILITY_RECONNECTING = "reconnecting";

    public AgentChannelView {
        supportedMsgTypes = supportedMsgTypes == null ? List.of() : List.copyOf(supportedMsgTypes);
    }
}
