package com.md.agentplatform.model.channel.response;

import com.md.agentplatform.model.channel.entity.ChannelBindingEntity;
import com.md.agentplatform.model.channel.model.ChannelKind;

import java.util.List;
import java.util.Map;

/** 页面用的渠道行：数据库内容 + 运行时状态。 */
public record ChannelView(
        String channelId,
        String channelType,
        String typeLabel,
        ChannelKind kind,
        String displayName,
        String description,
        String ownerId,
        String defaultAgentId,
        String dmScope,
        String replyStyle,
        Map<String, Object> properties,
        boolean enabled,
        String status,
        Integer version,
        Integer publishedVersion,
        Long publishedAtMs,
        Long createdAtMs,
        Long updatedAtMs,
        String createdBy,
        String updatedBy,
        List<ChannelBindingEntity> bindings,
        ChannelRuntimeStatus runtime) {
}
