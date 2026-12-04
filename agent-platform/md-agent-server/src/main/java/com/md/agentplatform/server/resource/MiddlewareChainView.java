package com.md.agentplatform.server.resource;

import java.util.List;

/** 全局中间件链说明。 */
public record MiddlewareChainView(
        List<String> global,
        String note) {
}
