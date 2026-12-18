package com.md.agentplatform.server.channel;

/**
 * 渠道主动发送消息的统一请求。
 *
 * <p>平台内不同渠道对“会话类型”的取值不同，但对外统一用：
 * {@code group} 表示群聊，{@code single} 表示单聊/用户。具体平台适配器负责翻译成协议字段。
 */
public record OutboundMessage(
        String chatId,
        String chatType,
        String msgType,
        String content) {

    public static final String MSG_TYPE_MARKDOWN = "markdown";
    public static final String MSG_TYPE_TEXT = "text";
}
