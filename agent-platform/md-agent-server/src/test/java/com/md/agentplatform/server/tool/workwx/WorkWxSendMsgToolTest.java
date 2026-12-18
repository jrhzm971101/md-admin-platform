package com.md.agentplatform.server.tool.workwx;

import com.fasterxml.jackson.databind.JsonNode;
import com.md.agentplatform.server.channel.AgentChannelView;
import com.md.agentplatform.server.channel.ChannelRuntime;
import com.md.agentplatform.server.channel.ChannelSendResult;
import com.md.agentplatform.server.channel.OutboundMessage;
import com.md.agentplatform.server.util.JsonUtil;
import io.agentscope.core.tool.Tool;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkWxSendMsgToolTest {

    @Test
    void beanExposesChannelListAndSendToolsTogether() {
        Set<String> toolNames = Arrays.stream(WorkWxSendMsgTool.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(Tool.class))
                .map(method -> method.getAnnotation(Tool.class).name())
                .collect(Collectors.toSet());

        assertEquals(Set.of("channel-list", "workwx-send-msg"), toolNames);
    }

    @Test
    void listsChannelsWithDisplayNameDescriptionAndSafeMetadata() {
        ChannelRuntime runtime = mock(ChannelRuntime.class);
        when(runtime.listOutboundChannels("wecom-bot", "环境"))
                .thenReturn(List.of(new AgentChannelView(
                        "deploy-bot",
                        "环境部署小助手",
                        "负责环境发布、回滚与部署通知",
                        "wecom-bot",
                        "企业微信机器人（长连接）",
                        AgentChannelView.AVAILABILITY_READY,
                        List.of("markdown", "text"))));
        WorkWxSendMsgTool tool = new WorkWxSendMsgTool(runtime);

        JsonNode result = JsonUtil.parse(tool.listChannels("环境", "wecom-bot"));

        assertTrue(result.path("success").asBoolean());
        assertEquals(1, result.path("count").asInt());
        JsonNode channel = result.path("channels").get(0);
        assertEquals("deploy-bot", channel.path("channelId").asText());
        assertEquals("环境部署小助手", channel.path("displayName").asText());
        assertEquals("负责环境发布、回滚与部署通知", channel.path("description").asText());
        assertEquals("ready", channel.path("availability").asText());
        assertEquals("markdown", channel.path("supportedMsgTypes").get(0).asText());
        assertFalse(channel.has("properties"), "渠道列表不能暴露凭据或内部属性");
        verify(runtime).listOutboundChannels("wecom-bot", "环境");
    }

    @Test
    void listFailureIsReturnedAsStructuredError() {
        ChannelRuntime runtime = mock(ChannelRuntime.class);
        when(runtime.listOutboundChannels(null, null))
                .thenThrow(new IllegalStateException("数据库不可用"));
        WorkWxSendMsgTool tool = new WorkWxSendMsgTool(runtime);

        JsonNode result = JsonUtil.parse(tool.listChannels(null, null));

        assertFalse(result.path("success").asBoolean());
        assertEquals(0, result.path("count").asInt());
        assertTrue(result.path("error").asText().contains("数据库不可用"));
    }

    @Test
    void sendsMarkdownThroughChannelIdAndReturnsStructuredSuccess() {
        ChannelRuntime runtime = mock(ChannelRuntime.class);
        when(runtime.sendMessage(eq("环境部署小助手"), any(OutboundMessage.class)))
                .thenReturn(ChannelSendResult.success(
                        "环境部署小助手", "wecom-bot", "chat-1", "group", "markdown", 12));
        WorkWxSendMsgTool tool = new WorkWxSendMsgTool(runtime);

        JsonNode result = JsonUtil.parse(tool.sendMsg(
                "有 3 条新告警", "chat-1", "group", "环境部署小助手"));

        assertTrue(result.path("success").asBoolean());
        assertEquals("环境部署小助手", result.path("channelId").asText());
        assertEquals("wecom-bot", result.path("channelType").asText());
        ArgumentCaptor<OutboundMessage> captor = ArgumentCaptor.forClass(OutboundMessage.class);
        verify(runtime).sendMessage(eq("环境部署小助手"), captor.capture());
        assertEquals("chat-1", captor.getValue().chatId());
        assertEquals("markdown", captor.getValue().msgType());
        assertTrue(captor.getValue().content().contains("有 3 条新告警"));
    }

    @Test
    void omittedChannelUsesUniqueLiveWeComChannel() {
        ChannelRuntime runtime = mock(ChannelRuntime.class);
        when(runtime.liveChannelIds("wecom-bot")).thenReturn(List.of("环境部署小助手"));
        when(runtime.sendMessage(eq("环境部署小助手"), any(OutboundMessage.class)))
                .thenReturn(ChannelSendResult.success(
                        "环境部署小助手", "wecom-bot", "user-1", "single", "markdown", 8));
        WorkWxSendMsgTool tool = new WorkWxSendMsgTool(runtime);

        JsonNode result = JsonUtil.parse(tool.sendMsg("通知", "user-1", "single", null));

        assertTrue(result.path("success").asBoolean());
        verify(runtime).sendMessage(eq("环境部署小助手"), any(OutboundMessage.class));
    }

    @Test
    void multipleLiveChannelsRequireExplicitChannelId() {
        ChannelRuntime runtime = mock(ChannelRuntime.class);
        when(runtime.liveChannelIds("wecom-bot")).thenReturn(List.of("渠道A", "渠道B"));
        WorkWxSendMsgTool tool = new WorkWxSendMsgTool(runtime);

        JsonNode result = JsonUtil.parse(tool.sendMsg("通知", "chat-1", "group", null));

        assertFalse(result.path("success").asBoolean());
        assertEquals(ChannelSendResult.ERROR_INVALID_ARGUMENT,
                result.path("errorCode").asText());
        assertTrue(result.path("error").asText().contains("渠道A"));
        verify(runtime, never()).sendMessage(any(), any());
    }

    @Test
    void invalidInputsFailBeforeTouchingChannel() {
        ChannelRuntime runtime = mock(ChannelRuntime.class);
        WorkWxSendMsgTool tool = new WorkWxSendMsgTool(runtime);

        JsonNode blankText = JsonUtil.parse(tool.sendMsg(" ", "chat-1", "group", "c"));
        JsonNode badChatType = JsonUtil.parse(tool.sendMsg("通知", "chat-1", "all", "c"));

        assertFalse(blankText.path("success").asBoolean());
        assertFalse(badChatType.path("success").asBoolean());
        assertEquals(ChannelSendResult.ERROR_INVALID_ARGUMENT,
                badChatType.path("errorCode").asText());
        verify(runtime, never()).sendMessage(any(), any());
    }

    @Test
    void channelFailureIsNotReportedAsSuccess() {
        ChannelRuntime runtime = mock(ChannelRuntime.class);
        when(runtime.liveChannelIds("wecom-bot")).thenReturn(List.of("环境部署小助手"));
        when(runtime.sendMessage(eq("环境部署小助手"), any(OutboundMessage.class)))
                .thenReturn(ChannelSendResult.failure(
                        "环境部署小助手", "wecom-bot", "chat-1", "group", "markdown",
                        ChannelSendResult.ERROR_CHANNEL_NOT_CONNECTED, "渠道未连接", 50));
        WorkWxSendMsgTool tool = new WorkWxSendMsgTool(runtime);

        JsonNode result = JsonUtil.parse(tool.sendMsg("通知", "chat-1", "group", null));

        assertFalse(result.path("success").asBoolean());
        assertEquals(ChannelSendResult.ERROR_CHANNEL_NOT_CONNECTED,
                result.path("errorCode").asText());
    }

    @Test
    void explicitDefaultValueIsNotTreatedAsLegacyAlias() {
        ChannelRuntime runtime = mock(ChannelRuntime.class);
        when(runtime.sendMessage(eq("default"), any(OutboundMessage.class)))
                .thenReturn(ChannelSendResult.failure(
                        "default", null, "chat-1", "group", "markdown",
                        ChannelSendResult.ERROR_CHANNEL_NOT_FOUND, "渠道不存在", 1));
        WorkWxSendMsgTool tool = new WorkWxSendMsgTool(runtime);

        JsonNode result = JsonUtil.parse(tool.sendMsg("通知", "chat-1", "group", "default"));

        assertFalse(result.path("success").asBoolean());
        verify(runtime).sendMessage(eq("default"), any(OutboundMessage.class));
        verify(runtime, never()).liveChannelIds("wecom-bot");
    }
}
