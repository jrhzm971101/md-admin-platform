package com.md.agentplatform.server.controlplane.store;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.channel.entity.ChannelBindingEntity;
import com.md.agentplatform.model.channel.entity.ChannelEntity;
import com.md.agentplatform.model.channel.model.ChannelDefinitionBundle;
import com.md.agentplatform.model.resource.entity.ResourceVersionEntity;
import com.md.agentplatform.server.controlplane.store.mapper.ChannelBindingMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ChannelMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ResourceVersionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 渠道主表与绑定行的持久化。 */
final class ChannelControlPlaneStore {

    private static final Logger log = LoggerFactory.getLogger(ChannelControlPlaneStore.class);

    private final ChannelMapper channelMapper;
    private final ChannelBindingMapper bindingMapper;
    private final ResourceVersionMapper versionMapper;
    private final ControlPlanePayloadValidator payloadValidator;

    ChannelControlPlaneStore(
            ChannelMapper channelMapper,
            ChannelBindingMapper bindingMapper,
            ResourceVersionMapper versionMapper,
            ControlPlanePayloadValidator payloadValidator) {
        this.channelMapper = channelMapper;
        this.bindingMapper = bindingMapper;
        this.versionMapper = versionMapper;
        this.payloadValidator = payloadValidator;
    }

    List<ChannelEntity> list() {
        return channelMapper.selectList(Wrappers.<ChannelEntity>lambdaQuery()
                .orderByDesc(ChannelEntity::getUpdatedAtMs)
                .orderByAsc(ChannelEntity::getChannelId));
    }

    ChannelEntity find(String channelId) {
        return isBlank(channelId) ? null : channelMapper.selectById(channelId);
    }

    ChannelDefinitionBundle loadBundle(String channelId) {
        ChannelEntity channel = find(channelId);
        return channel == null ? null : new ChannelDefinitionBundle(channel, loadBindings(channelId));
    }

    List<ChannelDefinitionBundle> loadAllBundles() {
        List<ChannelEntity> channels = list();
        if (channels.isEmpty()) return List.of();
        Map<String, List<ChannelBindingEntity>> byChannel = new HashMap<>();
        for (ChannelBindingEntity binding : bindingMapper.selectList(
                Wrappers.<ChannelBindingEntity>lambdaQuery()
                        .orderByAsc(ChannelBindingEntity::getChannelId)
                        .orderByAsc(ChannelBindingEntity::getSortOrder)
                        .orderByAsc(ChannelBindingEntity::getId))) {
            byChannel.computeIfAbsent(binding.getChannelId(), key -> new ArrayList<>()).add(binding);
        }
        List<ChannelDefinitionBundle> bundles = new ArrayList<>(channels.size());
        for (ChannelEntity channel : channels) {
            bundles.add(new ChannelDefinitionBundle(
                    channel, byChannel.getOrDefault(channel.getChannelId(), List.of())));
        }
        return bundles;
    }

    boolean create(ChannelDefinitionBundle bundle, String operator) {
        payloadValidator.validateChannel(bundle);
        ChannelEntity channel = bundle.channel();
        if (channelMapper.selectById(channel.getChannelId()) != null) return false;
        channel.initGovernance(operator, System.currentTimeMillis());
        channelMapper.insert(channel);
        replaceBindings(channel.getChannelId(), bundle.bindings());
        log.info("控制面新建 channel: {} operator={}", channel.getChannelId(), operator);
        return true;
    }

    boolean save(ChannelDefinitionBundle bundle, String operator) {
        payloadValidator.validateChannel(bundle);
        ChannelEntity channel = bundle.channel();
        ChannelEntity existing = channelMapper.selectById(channel.getChannelId());
        if (existing == null) return false;
        channel.advanceDraft(existing, operator, System.currentTimeMillis());
        channelMapper.deleteById(channel.getChannelId());
        channelMapper.insert(channel);
        replaceBindings(channel.getChannelId(), bundle.bindings());
        log.info("控制面保存 channel 草稿: {} → v{} operator={}",
                channel.getChannelId(), channel.getVersion(), operator);
        return true;
    }

    void delete(String channelId) {
        if (isBlank(channelId)) return;
        channelMapper.deleteById(channelId);
        bindingMapper.delete(Wrappers.<ChannelBindingEntity>lambdaQuery()
                .eq(ChannelBindingEntity::getChannelId, channelId));
        int snapshots = versionMapper.delete(Wrappers.<ResourceVersionEntity>lambdaQuery()
                .eq(ResourceVersionEntity::getResourceType, ResourceType.CHANNEL.name())
                .eq(ResourceVersionEntity::getResourceName, channelId));
        log.info("控制面删除 channel: {}（含其绑定与 {} 份版本快照）", channelId, snapshots);
    }

    List<String> findReferencing(String agentName) {
        return isBlank(agentName)
                ? List.of()
                : bindingMapper.findChannelIdsByAgentId(agentName);
    }

    void replaceBindings(String channelId, List<ChannelBindingEntity> bindings) {
        bindingMapper.delete(Wrappers.<ChannelBindingEntity>lambdaQuery()
                .eq(ChannelBindingEntity::getChannelId, channelId));
        if (bindings == null || bindings.isEmpty()) return;
        int order = 0;
        for (ChannelBindingEntity binding : bindings) {
            binding.setId(null);
            binding.setChannelId(channelId);
            if (binding.getSortOrder() == null) binding.setSortOrder(order);
            bindingMapper.insert(binding);
            order++;
        }
    }

    private List<ChannelBindingEntity> loadBindings(String channelId) {
        return bindingMapper.selectList(Wrappers.<ChannelBindingEntity>lambdaQuery()
                .eq(ChannelBindingEntity::getChannelId, channelId)
                .orderByAsc(ChannelBindingEntity::getSortOrder)
                .orderByAsc(ChannelBindingEntity::getId));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
