package com.md.agentplatform.server.channel;

/**
 * 渠道主动出站发送能力。
 *
 * <p>不是所有渠道都能主动推送：官方回调式通道主要承担接收和回复，
 * 长连接 Bot 通道才具备独立的主动发送能力。因此作为能力接口单独暴露，
 * 不污染 {@link ChannelAdapter} 的基础生命周期契约。
 */
public interface OutboundChannel {

    /** 当前渠道是否支持该消息类型。 */
    boolean supports(String msgType);

    /** 主动发送一条消息；失败必须返回明确错误，不能静默当作成功。 */
    ChannelSendResult send(OutboundMessage message);
}
