package com.md.agentplatform.model.channel.request;

import com.md.agentplatform.model.channel.entity.ChannelBindingEntity;
import com.md.agentplatform.model.channel.entity.ChannelEntity;

import java.util.List;

/** 渠道写入载荷：渠道主表 + 全部绑定行。 */
public record ChannelUpsertRequest(
        ChannelEntity channel,
        List<ChannelBindingEntity> bindings) {
}
