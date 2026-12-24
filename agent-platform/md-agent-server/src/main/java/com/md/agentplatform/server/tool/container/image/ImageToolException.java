package com.md.agentplatform.server.tool.container.image;

/** 镜像工具向模型返回的可读失败原因；消息中不得包含凭据。 */
public class ImageToolException extends RuntimeException {
    public ImageToolException(String message) {
        super(message);
    }

    public ImageToolException(String message, Throwable cause) {
        super(message, cause);
    }
}
