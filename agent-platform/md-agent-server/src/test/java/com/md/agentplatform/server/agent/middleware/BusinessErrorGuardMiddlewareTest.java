package com.md.agentplatform.server.agent.middleware;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BusinessErrorGuardMiddlewareTest {

    @Test
    void 识别非零errcode并忽略成功结果() {
        assertTrue(BusinessErrorGuardMiddleware.hasBusinessError(
                "{ \"errcode\": 640442, \"errmsg\": \"编辑冲突\" }"));
        assertTrue(BusinessErrorGuardMiddleware.hasBusinessError(
                "{\\\"errcode\\\":640442,\\\"errmsg\\\":\\\"编辑冲突\\\"}"));
        assertFalse(BusinessErrorGuardMiddleware.hasBusinessError(
                "{ \"errcode\": 0, \"errmsg\": \"ok\" }"));
        assertFalse(BusinessErrorGuardMiddleware.hasBusinessError("普通成功文本"));
    }
}
