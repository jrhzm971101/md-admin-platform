package com.md.agentplatform.server.channel;

import com.md.agentplatform.model.channel.entity.ChannelEntity;
import com.md.agentplatform.model.channel.model.ChannelDefinitionBundle;
import com.md.agentplatform.model.channel.model.ChannelKind;
import com.md.agentplatform.model.channel.model.ChannelTypeDescriptor;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.messaging.BotInstanceManager;
import io.agentscope.harness.agent.gateway.channel.ChannelConfig;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Constructor;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChannelRuntimeOutboundTest {

    private final ControlPlaneStore store = mock(ControlPlaneStore.class);
    private final ChannelTypeRegistry registry = mock(ChannelTypeRegistry.class);
    private final ChannelRuntime runtime = new ChannelRuntime(
            store,
            registry,
            mock(ChannelValidator.class),
            mock(AgentGatewayRuntime.class),
            mock(BotInstanceManager.class),
            mock(ChannelRouteTable.class));
    private final OutboundMessage message =
            new OutboundMessage("chat-1", "group", "markdown", "hello");

    @Test
    void missingDisabledAndStoppedChannelsReturnExplicitFailures() throws Exception {
        ChannelSendResult missing = runtime.sendMessage("missing", message);
        assertFalse(missing.success());
        assertEquals(ChannelSendResult.ERROR_CHANNEL_NOT_FOUND, missing.errorCode());

        ChannelEntity disabled = channel("disabled", false);
        when(store.loadChannelBundle("disabled"))
                .thenReturn(new ChannelDefinitionBundle(disabled, List.of()));
        ChannelSendResult disabledResult = runtime.sendMessage("disabled", message);
        assertFalse(disabledResult.success());
        assertEquals(ChannelSendResult.ERROR_CHANNEL_DISABLED, disabledResult.errorCode());

        ChannelEntity enabled = channel("stopped", true);
        when(store.loadChannelBundle("stopped"))
                .thenReturn(new ChannelDefinitionBundle(enabled, List.of()));
        ChannelSendResult stopped = runtime.sendMessage("stopped", message);
        assertFalse(stopped.success());
        assertEquals(ChannelSendResult.ERROR_CHANNEL_NOT_RUNNING, stopped.errorCode());
    }

    @Test
    void liveOutboundChannelIsInvokedWithMessage() throws Exception {
        ChannelEntity entity = channel("wecom", true);
        when(store.loadChannelBundle("wecom"))
                .thenReturn(new ChannelDefinitionBundle(entity, List.of()));
        StubOutboundAdapter adapter = new StubOutboundAdapter();
        putLive(runtime, "wecom", adapter);

        ChannelSendResult result = runtime.sendMessage("wecom", message);

        assertTrue(result.success());
        assertEquals("wecom", result.channelId());
        assertEquals("chat-1", adapter.received.chatId());
    }

    @Test
    void disconnectedOutboundAdapterOwnsReconnectDecision() throws Exception {
        ChannelEntity entity = channel("reconnecting", true);
        when(store.loadChannelBundle("reconnecting"))
                .thenReturn(new ChannelDefinitionBundle(entity, List.of()));
        StubOutboundAdapter adapter = new StubOutboundAdapter("reconnecting", false);
        putLive(runtime, "reconnecting", adapter);

        ChannelSendResult result = runtime.sendMessage("reconnecting", message);

        assertTrue(adapter.invoked, "断开时应交给适配器等待重连，而不是在运行时入口直接拒绝");
        assertFalse(result.success());
        assertEquals(ChannelSendResult.ERROR_CHANNEL_NOT_CONNECTED, result.errorCode());
    }

    @Test
    void adapterWithoutOutboundCapabilityIsRejected() throws Exception {
        ChannelEntity entity = channel("callback", true);
        when(store.loadChannelBundle("callback"))
                .thenReturn(new ChannelDefinitionBundle(entity, List.of()));
        ChannelAdapter adapter = new ChannelAdapter() {
            @Override public String channelId() { return "callback"; }
            @Override public String channelType() { return "feishu"; }
            @Override public ChannelConfig routing() { return ChannelConfig.builder("callback").build(); }
            @Override public void start() {}
            @Override public void stop() {}
            @Override public boolean isAlive() { return true; }
        };
        putLive(runtime, "callback", adapter);

        ChannelSendResult result = runtime.sendMessage("callback", message);

        assertFalse(result.success());
        assertEquals(ChannelSendResult.ERROR_OUTBOUND_UNSUPPORTED, result.errorCode());
    }

    @Test
    void listOutboundChannelsReturnsSafeSelectableMetadataAndFilters() throws Exception {
        stubDescriptor();
        ChannelEntity deployment = channel("deploy-bot", "wecom-bot", "环境部署小助手",
                "负责环境发布、回滚与部署通知", true);
        ChannelEntity duty = channel("duty-bot", "wecom-bot", "值班通知助手",
                "负责值班告警通知", true);
        ChannelEntity disabled = channel("disabled-bot", "wecom-bot", "已停用机器人",
                "不应出现在列表中", false);
        ChannelEntity inboundOnly = channel("callback-bot", "wecom", "回调机器人",
                "不支持主动发送", true);
        when(store.loadAllChannelBundles()).thenReturn(List.of(
                new ChannelDefinitionBundle(deployment, List.of()),
                new ChannelDefinitionBundle(duty, List.of()),
                new ChannelDefinitionBundle(disabled, List.of()),
                new ChannelDefinitionBundle(inboundOnly, List.of())));
        putLive(runtime, "deploy-bot", new StubOutboundAdapter("deploy-bot", true));
        putLive(runtime, "duty-bot", new StubOutboundAdapter("duty-bot", false));
        putLive(runtime, "disabled-bot", new StubOutboundAdapter("disabled-bot", true));
        putLive(runtime, "callback-bot", new InboundOnlyAdapter("callback-bot"));

        List<AgentChannelView> all = runtime.listOutboundChannels(null, null);
        Map<String, AgentChannelView> byId = all.stream()
                .collect(Collectors.toMap(AgentChannelView::channelId, Function.identity()));

        assertEquals(2, all.size());
        AgentChannelView deploymentView = byId.get("deploy-bot");
        assertEquals("环境部署小助手", deploymentView.displayName());
        assertEquals("负责环境发布、回滚与部署通知", deploymentView.description());
        assertEquals("企业微信机器人（长连接）", deploymentView.typeLabel());
        assertEquals(AgentChannelView.AVAILABILITY_READY, deploymentView.availability());
        assertEquals(List.of("markdown", "text"), deploymentView.supportedMsgTypes());
        assertEquals(AgentChannelView.AVAILABILITY_RECONNECTING,
                byId.get("duty-bot").availability());

        assertEquals(List.of("deploy-bot"),
                runtime.listOutboundChannels(null, "环境发布").stream()
                        .map(AgentChannelView::channelId).toList());
        assertEquals(List.of("deploy-bot"),
                runtime.listOutboundChannels("wecom-bot", "小助手").stream()
                        .map(AgentChannelView::channelId).toList());
        assertTrue(runtime.listOutboundChannels("feishu", null).isEmpty());
    }

    private static ChannelEntity channel(String id, boolean enabled) {
        return channel(id, "wecom-bot", id, null, enabled);
    }

    private static ChannelEntity channel(String id, String type, String displayName,
                                         String description, boolean enabled) {
        ChannelEntity entity = new ChannelEntity();
        entity.setChannelId(id);
        entity.setChannelType(type);
        entity.setDisplayName(displayName);
        entity.setDescription(description);
        entity.setEnabled(enabled);
        return entity;
    }

    private void stubDescriptor() {
        ChannelAdapterFactory factory = mock(ChannelAdapterFactory.class);
        when(factory.descriptor()).thenReturn(new ChannelTypeDescriptor(
                "wecom-bot",
                "企业微信机器人（长连接）",
                ChannelKind.BOT,
                "测试描述",
                List.of(),
                null,
                null));
        when(registry.find("wecom-bot")).thenReturn(Optional.of(factory));
    }

    @SuppressWarnings("unchecked")
    private static void putLive(ChannelRuntime runtime, String channelId, ChannelAdapter adapter)
            throws Exception {
        Class<?> liveClass = Class.forName("com.md.agentplatform.server.channel.ChannelRuntime$LiveChannel");
        Constructor<?> constructor = liveClass.getDeclaredConstructor(ChannelAdapter.class, String.class);
        constructor.setAccessible(true);
        Object live = constructor.newInstance(adapter, "fingerprint");
        Map<String, Object> map = (Map<String, Object>) ReflectionTestUtils.getField(runtime, "live");
        map.put(channelId, live);
    }

    private static final class StubOutboundAdapter implements ChannelAdapter, OutboundChannel {
        private final String channelId;
        private final boolean alive;
        private OutboundMessage received;
        private boolean invoked;

        private StubOutboundAdapter() {
            this("wecom", true);
        }

        private StubOutboundAdapter(String channelId, boolean alive) {
            this.channelId = channelId;
            this.alive = alive;
        }

        @Override public String channelId() { return channelId; }
        @Override public String channelType() { return "wecom-bot"; }
        @Override public ChannelConfig routing() { return ChannelConfig.builder(channelId).build(); }
        @Override public void start() {}
        @Override public void stop() {}
        @Override public boolean isAlive() { return alive; }
        @Override public boolean supports(String msgType) {
            return "markdown".equals(msgType) || "text".equals(msgType);
        }

        @Override
        public ChannelSendResult send(OutboundMessage message) {
            this.invoked = true;
            this.received = message;
            if (!alive) {
                return ChannelSendResult.failure(
                        channelId, channelType(), message.chatId(), message.chatType(),
                        message.msgType(), ChannelSendResult.ERROR_CHANNEL_NOT_CONNECTED,
                        "未连接", 1);
            }
            return ChannelSendResult.success(
                    channelId(), channelType(), message.chatId(), message.chatType(),
                    message.msgType(), 1);
        }
    }

    private static final class InboundOnlyAdapter implements ChannelAdapter {
        private final String channelId;

        private InboundOnlyAdapter(String channelId) {
            this.channelId = channelId;
        }

        @Override public String channelId() { return channelId; }
        @Override public String channelType() { return "wecom"; }
        @Override public ChannelConfig routing() { return ChannelConfig.builder(channelId).build(); }
        @Override public void start() {}
        @Override public void stop() {}
        @Override public boolean isAlive() { return true; }
    }
}
