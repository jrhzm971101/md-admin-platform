package com.md.agentplatform.server.tool.container;

/** Rancher 工具向模型返回的可读失败原因；消息中不得包含 API Key。 */
class RancherApiException extends RuntimeException {

    RancherApiException(String message) {
        super(message);
    }

    RancherApiException(String message, Throwable cause) {
        super(message, cause);
    }
}
