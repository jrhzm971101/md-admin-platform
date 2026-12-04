package com.md.agentplatform.server.resource;

import com.md.agentplatform.server.controlplane.store.entity.SkillMetaEntity;

import java.util.Map;

/** Skill 详情视图。 */
public record SkillDetail(
        SkillMetaEntity meta,
        String body,
        Map<String, String> resources) {
}
