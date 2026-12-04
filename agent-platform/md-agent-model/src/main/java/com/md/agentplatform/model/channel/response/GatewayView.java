package com.md.agentplatform.model.channel.response;

import java.util.List;

/** 页面用的网关视图。 */
public record GatewayView(
        String mainAgentId,
        String description,
        Long updatedAtMs,
        String updatedBy,
        ManagedGateway runtime,
        List<String> candidates) {
}
