package com.md.agentplatform.model.channel.response;

import com.md.agentplatform.model.channel.model.ChannelKind;

/** 一个渠道的运行时状态。 */
public record ChannelRuntimeStatus(
        String channelId,
        String channelType,
        String typeLabel,
        ChannelKind kind,
        boolean enabled,
        String status,
        Integer publishedVersion,
        boolean started,
        boolean alive,
        String error,
        int bindingCount,
        Long appliedAtMs) {
}
