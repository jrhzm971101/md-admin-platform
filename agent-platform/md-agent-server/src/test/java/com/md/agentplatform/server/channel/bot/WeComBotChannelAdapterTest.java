package com.md.agentplatform.server.channel.bot;

import com.md.agentplatform.server.channel.ChannelSendResult;
import com.md.agentplatform.server.channel.OutboundMessage;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.messaging.wecom.WeComBotInstance;
import com.md.agentplatform.server.messaging.wecom.WorkWxWsClient;
import io.agentscope.harness.agent.gateway.channel.ChannelConfig;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WeComBotChannelAdapterTest {

    private final WeComBotInstance bot = mock(WeComBotInstance.class);
    private final WorkWxWsClient client = mock(WorkWxWsClient.class);
    private final PlatformRuntimeProperties runtimeProperties = runtimeProperties(Duration.ofMillis(20));
    private final WeComBotChannelAdapter adapter = new WeComBotChannelAdapter(
            "环境部署小助手",
            ChannelConfig.builder("wecom-bot").build(),
            null,
            bot,
            runtimeProperties);

    @Test
    void sendsMarkdownThroughLiveWebSocketAndReturnsStructuredResult() {
        when(bot.isAlive()).thenReturn(true);
        when(bot.getClient()).thenReturn(client);
        when(client.isConnected()).thenReturn(true);
        when(client.pushMarkdown("chat-1", "group", "hello")).thenReturn(true);

        ChannelSendResult result = adapter.send(
                new OutboundMessage("chat-1", "group", "markdown", "hello"));

        assertTrue(result.success());
        assertEquals("环境部署小助手", result.channelId());
        assertEquals("chat-1", result.chatId());
        verify(client).pushMarkdown("chat-1", "group", "hello");
    }

    @Test
    void waitsBrieflyForReconnectBeforeSending() {
        when(bot.isAlive()).thenReturn(false, false, true);
        when(bot.getClient()).thenReturn(client);
        when(client.isConnected()).thenReturn(true);
        when(client.pushText("user-1", "single", "hello")).thenReturn(true);

        ChannelSendResult result = adapter.send(
                new OutboundMessage("user-1", "single", "text", "hello"));

        assertTrue(result.success());
        verify(client).pushText("user-1", "single", "hello");
    }

    @Test
    void returnsTimeoutInsteadOfPretendingDisconnectedSendSucceeded() {
        PlatformRuntimeProperties shortWait = runtimeProperties(Duration.ofMillis(5));
        WeComBotChannelAdapter shortAdapter = new WeComBotChannelAdapter(
                "channel", ChannelConfig.builder("wecom-bot").build(),
                null, bot, shortWait);
        when(bot.isAlive()).thenReturn(false);

        ChannelSendResult result = shortAdapter.send(
                new OutboundMessage("chat-1", "group", "markdown", "hello"));

        assertFalse(result.success());
        assertEquals(ChannelSendResult.ERROR_CHANNEL_NOT_CONNECTED, result.errorCode());
        verify(client, never()).pushMarkdown("chat-1", "group", "hello");
    }

    @Test
    void protocolLevelFailureIsReturnedWithoutOuterRetryLoop() {
        when(bot.isAlive()).thenReturn(true);
        when(bot.getClient()).thenReturn(client);
        when(client.isConnected()).thenReturn(true);
        when(client.pushMarkdown("chat-1", "group", "hello")).thenReturn(false);

        ChannelSendResult result = adapter.send(
                new OutboundMessage("chat-1", "group", "markdown", "hello"));

        assertFalse(result.success());
        assertEquals(ChannelSendResult.ERROR_SEND_FAILED, result.errorCode());
        verify(client).pushMarkdown("chat-1", "group", "hello");
    }

    @Test
    void invalidArgumentsAreRejectedBeforeTouchingConnection() {
        ChannelSendResult result = adapter.send(
                new OutboundMessage("chat-1", "unknown", "markdown", "hello"));

        assertFalse(result.success());
        assertEquals(ChannelSendResult.ERROR_INVALID_ARGUMENT, result.errorCode());
        verify(bot, never()).isAlive();
    }

    private static PlatformRuntimeProperties runtimeProperties(Duration maxWait) {
        PlatformRuntimeProperties properties = new PlatformRuntimeProperties();
        properties.getMessaging().getWecomBot().setSendRetryMaxWait(maxWait);
        properties.getMessaging().getWecomBot().setReplyRetryDelay(Duration.ofMillis(1));
        return properties;
    }
}
