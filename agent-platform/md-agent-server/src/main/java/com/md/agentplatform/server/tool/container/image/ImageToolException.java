package com.md.agentplatform.server.tool.container.image;

/** 镜像工具向模型返回的可读失败原因；消息中不得包含凭据。 */
class ImageToolException extends RuntimeException {
    ImageToolException(String message) {
        super(message);
    }

    ImageToolException(String message, Throwable cause) {
        super(message, cause);
    }
}
