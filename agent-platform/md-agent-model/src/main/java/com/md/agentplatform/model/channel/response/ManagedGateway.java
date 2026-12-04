package com.md.agentplatform.model.channel.response;

import java.util.List;

/** 网关的运行时快照。 */
public record ManagedGateway(
        boolean built,
        String mainAgentId,
        List<String> agentIds,
        String routerDefault,
        String note,
        Long loadedAtMs) {

    public ManagedGateway {
        agentIds = agentIds == null ? List.of() : List.copyOf(agentIds);
    }
}
