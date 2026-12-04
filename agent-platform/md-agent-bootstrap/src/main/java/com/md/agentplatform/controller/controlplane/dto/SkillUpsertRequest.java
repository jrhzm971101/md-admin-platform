package com.md.agentplatform.controller.controlplane.dto;

import com.md.agentplatform.server.controlplane.store.entity.SkillMetaEntity;

import java.util.Map;

/** Skill 的一次完整提交：治理元数据、正文和附属文件。 */
public record SkillUpsertRequest(
        SkillMetaEntity meta,
        String body,
        Map<String, String> resources) {
}
