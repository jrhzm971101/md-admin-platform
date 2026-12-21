package com.md.agentplatform.server.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class UserFacingErrorsTest {

    @Test
    void modelTransportErrorDoesNotLeakProviderExceptionOrHost() {
        String message = UserFacingErrors.forAgentExecution(new IllegalStateException(
                "OpenAIException: HTTP transport error during streaming: Failed to resolve 'api.deepseek.com'"));

        assertEquals("模型服务暂时不可达，请稍后重试", message);
        assertFalse(message.contains("OpenAIException"));
        assertFalse(message.contains("deepseek"));
    }

    @Test
    void mapsCommonModelFailuresToActionableChineseMessages() {
        assertEquals("模型调用过于频繁或额度不足，请稍后重试",
                UserFacingErrors.forRagAnswer(new IllegalStateException("HTTP 429 rate limit exceeded")));
        assertEquals("模型鉴权失败，请联系管理员检查模型配置",
                UserFacingErrors.forAgentExecution(new IllegalStateException("401 invalid api key")));
        assertEquals("当前对话内容过长，请开启新会话或缩短输入后重试",
                UserFacingErrors.forAgentExecution(new IllegalStateException("context_length_exceeded")));
        assertEquals("请求处理超时，请稍后重试",
                UserFacingErrors.forAgentExecution(new IllegalStateException("request timed out")));
    }

    @Test
    void malformedPdfAndHeapFailureBecomeFriendlyIngestionMessages() {
        String malformed = UserFacingErrors.forDocumentIngestion(
                new IllegalStateException("Malformed input or input contains unmappable characters"));
        assertEquals("无法读取该文件，请确认文件未损坏、未加密且格式受支持", malformed);
        assertFalse(malformed.contains("Malformed"));

        assertEquals("文件结构较复杂或页面过大，当前环境无法解析，请联系管理员",
                UserFacingErrors.forDocumentIngestion(new OutOfMemoryError("Java heap space")));
        assertEquals("无法读取该文件，请确认文件未损坏、未加密且格式受支持",
                UserFacingErrors.forDocumentIngestion(new IllegalStateException("Invalid PDF header")));
    }
}
