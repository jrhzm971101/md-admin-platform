package com.md.agentplatform.server.agent.middleware;

/**
 * REACT 上下文守卫无法把请求压到预算内时返回的明确失败。
 *
 * <p>它发生在模型调用前，不依赖模型供应商的错误文案。
 */
public class ReactContextOverflowException extends RuntimeException {

    public ReactContextOverflowException(String message) {
        super(message);
    }
}
