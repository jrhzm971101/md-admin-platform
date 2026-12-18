package com.md.agentplatform.server.channel;

/**
 * 渠道主动发送结果。
 *
 * <p>工具层不应该用“调用没有抛异常”推断发送成功：连接断开、渠道未启用、
 * 目标会话不存在、平台返回业务错误都必须通过这个结果明确表达。
 */
public record ChannelSendResult(
        boolean success,
        String channelId,
        String channelType,
        String chatId,
        String chatType,
        String msgType,
        String errorCode,
        String errorMessage,
        long elapsedMs) {

    public static final String ERROR_INVALID_ARGUMENT = "INVALID_ARGUMENT";
    public static final String ERROR_CHANNEL_NOT_FOUND = "CHANNEL_NOT_FOUND";
    public static final String ERROR_CHANNEL_DISABLED = "CHANNEL_DISABLED";
    public static final String ERROR_CHANNEL_NOT_RUNNING = "CHANNEL_NOT_RUNNING";
    public static final String ERROR_CHANNEL_NOT_CONNECTED = "CHANNEL_NOT_CONNECTED";
    public static final String ERROR_OUTBOUND_UNSUPPORTED = "OUTBOUND_UNSUPPORTED";
    public static final String ERROR_MSG_TYPE_UNSUPPORTED = "MESSAGE_TYPE_UNSUPPORTED";
    public static final String ERROR_SEND_FAILED = "SEND_FAILED";
    public static final String ERROR_INTERRUPTED = "INTERRUPTED";

    public static ChannelSendResult success(
            String channelId,
            String channelType,
            String chatId,
            String chatType,
            String msgType,
            long elapsedMs) {
        return new ChannelSendResult(
                true, channelId, channelType, chatId, chatType, msgType,
                null, null, Math.max(0L, elapsedMs));
    }

    public static ChannelSendResult failure(
            String channelId,
            String channelType,
            String chatId,
            String chatType,
            String msgType,
            String errorCode,
            String errorMessage,
            long elapsedMs) {
        return new ChannelSendResult(
                false, channelId, channelType, chatId, chatType, msgType,
                errorCode, errorMessage, Math.max(0L, elapsedMs));
    }
}
