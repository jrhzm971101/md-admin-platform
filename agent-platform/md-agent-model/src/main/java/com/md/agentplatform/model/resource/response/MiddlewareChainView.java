package com.md.agentplatform.model.resource.response;

import java.util.List;

/** 全局中间件链说明。 */
public record MiddlewareChainView(
        List<String> global,
        String note) {
}
