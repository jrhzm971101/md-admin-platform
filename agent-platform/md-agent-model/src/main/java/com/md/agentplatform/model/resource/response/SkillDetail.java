package com.md.agentplatform.model.resource.response;

import com.md.agentplatform.model.resource.entity.SkillMetaEntity;

import java.util.Map;

/** Skill 详情视图。 */
public record SkillDetail(
        SkillMetaEntity meta,
        String body,
        Map<String, String> resources) {
}
