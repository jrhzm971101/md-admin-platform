package com.md.agentplatform.model.permission.response;

/** 一条规则对某个具体工具的命中信息。 */
public record PermissionRuleMatchView(
        String ruleKey,
        String displayName,
        String behavior,
        String approvalMode,
        String ruleContent,
        String matchSource) {
}
