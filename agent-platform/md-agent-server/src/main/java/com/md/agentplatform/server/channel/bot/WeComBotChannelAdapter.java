package com.md.agentplatform.server.channel.bot;

import com.md.agentplatform.server.channel.BotChannelAdapter;
import com.md.agentplatform.server.channel.ChannelSendResult;
import com.md.agentplatform.server.channel.OutboundChannel;
import com.md.agentplatform.server.channel.OutboundMessage;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.messaging.BotInstance;
import com.md.agentplatform.server.messaging.InboundMessageHandler;
import com.md.agentplatform.server.messaging.config.WeComBotCredentials;
import com.md.agentplatform.server.messaging.wecom.WeComBotInstance;
import com.md.agentplatform.server.messaging.wecom.WorkWxWsClient;
import io.agentscope.harness.agent.gateway.channel.ChannelConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/**
 * 企微长连接机器人的通道适配器 —— 把本项目的 {@link WeComBotInstance} 接到渠道治理上。
 *
 * <h2>为什么构造时就 new 出 BotInstance（而不是延迟到 start）</h2>
 * {@link WeComBotInstance} 的构造器只做"建线程池 + 存配置"，真正连 WS 在 {@code start()} 里。
 * 构造即就绪，于是"凭据翻不动"这类错误会在造适配器的瞬间抛出，
 * 由 {@code ChannelRuntime} 记成该渠道的装配失败原因 —— 而不是等到 start 时再报一个更绕的错。
 *
 * <h2>start / stop 直接转发给 BotInstance</h2>
 * 与官方通道不同，长连接通道没有"先 bindGateway"这一步：它的收发完全走自己的链路
 * （收：WS → {@code InboundMessageHandler}；发：渲染器 → WS push）。
 * 路由配置 {@link #routing()} 在这里只用于"消息该给哪个 agent"这一件事。
 */
public final class WeComBotChannelAdapter implements BotChannelAdapter, OutboundChannel {

    private static final Logger log = LoggerFactory.getLogger(WeComBotChannelAdapter.class);

    /** 渠道类型 id（= 库里 {@code md_channel.channel_type} 的取值之一）。 */
    public static final String TYPE_ID = "wecom-bot";

    private final String channelId;
    private final ChannelConfig routing;
    private final WeComBotCredentials credentials;
    private final WeComBotInstance bot;
    private final PlatformRuntimeProperties runtimeProperties;

    public WeComBotChannelAdapter(String channelId, ChannelConfig routing, WeComBotCredentials credentials,
                                  InboundMessageHandler handler, Runnable onHealthChange,
                                  PlatformRuntimeProperties runtimeProperties) {
        this(channelId, routing, credentials,
                new WeComBotInstance(channelId, credentials, handler, onHealthChange, runtimeProperties),
                runtimeProperties);
    }

    WeComBotChannelAdapter(String channelId, ChannelConfig routing, WeComBotCredentials credentials,
                           WeComBotInstance bot, PlatformRuntimeProperties runtimeProperties) {
        this.channelId = channelId;
        this.routing = routing;
        this.credentials = credentials;
        this.bot = bot;
        this.runtimeProperties = runtimeProperties;
    }

    @Override
    public String channelId() {
        return channelId;
    }

    @Override
    public String channelType() {
        return TYPE_ID;
    }

    @Override
    public ChannelConfig routing() {
        return routing;
    }

    @Override
    public BotInstance bot() {
        return bot;
    }

    /** 账号标识取 botId —— 同平台配多个机器人时，绑定规则的 account 层靠它区分。 */
    @Override
    public String accountId() {
        return credentials.botId();
    }

    @Override
    public void start() {
        bot.start();
    }

    @Override
    public void stop() {
        bot.stop();
    }

    @Override
    public boolean isAlive() {
        return bot.isAlive();
    }

    @Override
    public boolean supports(String msgType) {
        String normalized = normalizeMsgType(msgType);
        return OutboundMessage.MSG_TYPE_MARKDOWN.equals(normalized)
                || OutboundMessage.MSG_TYPE_TEXT.equals(normalized);
    }

    /**
     * 通过当前企微 Bot 的 WebSocket 连接主动发送消息。
     *
     * <p>企微连接可能正在短暂重连，因此在配置的等待时间内轮询 {@link WeComBotInstance#isAlive()}；
     * 每次真正发送仍由 {@link WorkWxWsClient} 完成响应码校验和协议级重试。
     */
    @Override
    public ChannelSendResult send(OutboundMessage message) {
        long start = System.currentTimeMillis();
        String chatId = message == null ? null : trim(message.chatId());
        String chatType = normalizeChatType(message == null ? null : message.chatType());
        String msgType = normalizeMsgType(message == null ? null : message.msgType());
        String content = message == null ? null : message.content();

        if (chatId == null || chatId.isEmpty()) {
            return failure(chatId, chatType, msgType, ChannelSendResult.ERROR_INVALID_ARGUMENT,
                    "chatId 不能为空", start);
        }
        if (chatType == null) {
            return failure(chatId, null, msgType, ChannelSendResult.ERROR_INVALID_ARGUMENT,
                    "chatType 只支持 group 或 single", start);
        }
        if (!supports(msgType)) {
            return failure(chatId, chatType, msgType, ChannelSendResult.ERROR_MSG_TYPE_UNSUPPORTED,
                    "wecom-bot 渠道不支持消息类型: " + msgType, start);
        }
        if (content == null || content.isBlank()) {
            return failure(chatId, chatType, msgType, ChannelSendResult.ERROR_INVALID_ARGUMENT,
                    "content 不能为空", start);
        }

        long maxWaitMs = Math.max(1L,
                runtimeProperties.getMessaging().getWecomBot()
                        .getSendRetryMaxWait().toMillis());
        long retryDelayMs = Math.max(1L,
                runtimeProperties.getMessaging().getWecomBot()
                        .getReplyRetryDelay().toMillis());
        long deadline = start + maxWaitMs;
        while (true) {
            WorkWxWsClient client = bot.getClient();
            if (bot.isAlive() && client != null && client.isConnected()) {
                boolean ok = OutboundMessage.MSG_TYPE_TEXT.equals(msgType)
                        ? client.pushText(chatId, chatType, content)
                        : client.pushMarkdown(chatId, chatType, content);
                if (ok) {
                    log.info("[Channel] 主动发送成功 channel={} type={} chatId={} msgType={} elapsed={}ms",
                            channelId, TYPE_ID, chatId, msgType,
                            System.currentTimeMillis() - start);
                    return ChannelSendResult.success(
                            channelId, TYPE_ID, chatId, chatType, msgType,
                            System.currentTimeMillis() - start);
                }
                // WorkWxWsClient 已按协议做有限重试；这里不要再次包一层长循环，
                // 否则一次失败可能被放大成数十秒，并增加重复投递风险。
                log.warn("[Channel] 主动发送失败 channel={} type={} chatId={} msgType={} code={} elapsed={}ms",
                        channelId, TYPE_ID, chatId, msgType,
                        ChannelSendResult.ERROR_SEND_FAILED, System.currentTimeMillis() - start);
                return failure(chatId, chatType, msgType, ChannelSendResult.ERROR_SEND_FAILED,
                        "企业微信通道发送失败（已按协议重试）", start);
            }
            long now = System.currentTimeMillis();
            if (now >= deadline) {
                break;
            }
            try {
                Thread.sleep(Math.min(retryDelayMs, Math.max(1L, deadline - now)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return failure(chatId, chatType, msgType, ChannelSendResult.ERROR_INTERRUPTED,
                        "发送等待被中断", start);
            }
        }

        log.warn("[Channel] 主动发送失败 channel={} type={} chatId={} msgType={} code={} elapsed={}ms",
                channelId, TYPE_ID, chatId, msgType,
                ChannelSendResult.ERROR_CHANNEL_NOT_CONNECTED, System.currentTimeMillis() - start);
        return failure(chatId, chatType, msgType, ChannelSendResult.ERROR_CHANNEL_NOT_CONNECTED,
                "企业微信通道未连接，等待重连超时", start);
    }

    private ChannelSendResult failure(
            String chatId, String chatType, String msgType,
            String code, String message, long start) {
        return ChannelSendResult.failure(
                channelId, TYPE_ID, chatId, chatType, msgType, code, message,
                System.currentTimeMillis() - start);
    }

    private static String normalizeChatType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "group";
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "group", "group_chat", "群聊" -> "group";
            case "single", "single_chat", "私聊", "单聊", "user" -> "single";
            default -> null;
        };
    }

    private static String normalizeMsgType(String raw) {
        if (raw == null || raw.isBlank()) {
            return OutboundMessage.MSG_TYPE_MARKDOWN;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        return switch (value) {
            case "markdown", "md" -> OutboundMessage.MSG_TYPE_MARKDOWN;
            case "text", "plain" -> OutboundMessage.MSG_TYPE_TEXT;
            default -> value;
        };
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }
}
