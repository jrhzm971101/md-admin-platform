package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.model.agent.model.ToolMeta;
import com.md.agentplatform.model.chat.model.ApprovalMode;
import com.md.agentplatform.model.permission.model.PermissionRuleTargetRef;
import com.md.agentplatform.model.permission.response.PermissionRuleView;
import com.md.agentplatform.model.toolgroup.model.ToolGroupSpec;
import com.md.agentplatform.server.agent.AgentDefinitionResolver;
import com.md.agentplatform.server.agent.ToolCatalog;
import com.md.agentplatform.server.permission.PermissionRuleAdminService;
import com.md.agentplatform.server.permission.RuleContentMatcher;
import io.agentscope.core.message.ToolUseBlock;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把一批待确认工具调用解析成一张工单的审批人范围。
 *
 * <p>AgentScope 的 ASK 事件不携带平台侧 approvalMode，因此这里按当前 Agent 的
 * 有效工具关系和启用的 ASK 规则重新做一次确定性匹配。工单创建时会把结果固化下来，
 * 后续规则修改不会改变已经在等待处理的请求。
 */
@Component
public class ApprovalPolicyResolver {

    private final PermissionRuleAdminService rules;
    private final AgentDefinitionResolver definitions;
    private final ToolCatalog toolCatalog;

    public ApprovalPolicyResolver(
            PermissionRuleAdminService rules,
            AgentDefinitionResolver definitions,
            ToolCatalog toolCatalog) {
        this.rules = rules;
        this.definitions = definitions;
        this.toolCatalog = toolCatalog;
    }

    public ApprovalMode resolve(String agentName, List<ToolUseBlock> toolCalls) {
        AgentDefinition definition = definitions.resolve(agentName);
        if (definition == null || toolCalls == null || toolCalls.isEmpty()) {
            return ApprovalMode.SELF;
        }
        List<PermissionRuleView> askRules = rules.list().stream()
                .filter(PermissionRuleView::enabled)
                .filter(rule -> "ASK".equals(rule.behavior()))
                .toList();
        if (askRules.isEmpty()) {
            return ApprovalMode.SELF;
        }

        Map<String, String> beanByTool = new LinkedHashMap<>();
        for (ToolMeta tool : toolCatalog.list()) {
            beanByTool.put(tool.name(), tool.beanName());
        }

        ApprovalMode batch = ApprovalMode.SELF;
        for (ToolUseBlock toolCall : toolCalls) {
            ApprovalMode mode = resolveTool(definition, toolCall, askRules, beanByTool);
            batch = ApprovalMode.strongest(batch, mode);
        }
        return batch;
    }

    private static ApprovalMode resolveTool(
            AgentDefinition definition,
            ToolUseBlock toolCall,
            List<PermissionRuleView> askRules,
            Map<String, String> beanByTool) {
        if (toolCall == null || toolCall.getName() == null) {
            return ApprovalMode.SELF;
        }
        String toolName = toolCall.getName();
        String beanName = beanByTool.get(toolName);
        Map<String, Object> input = toolCall.getInput() == null
                ? Map.of() : toolCall.getInput();

        ApprovalMode result = ApprovalMode.SELF;
        for (PermissionRuleView rule : askRules) {
            if (!targetsTool(definition, rule.targets(), toolName, beanName)
                    || !RuleContentMatcher.matches(rule.ruleContent(), input)) {
                continue;
            }
            result = ApprovalMode.strongest(result, ApprovalMode.from(rule.approvalMode()));
            if (result == ApprovalMode.ADMIN) {
                return result;
            }
        }
        return result;
    }

    private static boolean targetsTool(
            AgentDefinition definition,
            List<PermissionRuleTargetRef> targets,
            String toolName,
            String beanName) {
        if (targets == null || targets.isEmpty()) {
            return false;
        }
        for (PermissionRuleTargetRef target : targets) {
            if ("TOOL".equals(target.targetType()) && toolName.equals(target.targetKey())) {
                return true;
            }
        }
        if (beanName == null || beanName.isBlank()) {
            return false;
        }
        for (PermissionRuleTargetRef target : targets) {
            if (!"TOOL_GROUP".equals(target.targetType())) {
                continue;
            }
            for (ToolGroupSpec group : definition.getToolGroups()) {
                if (target.targetKey().equals(group.groupKey())
                        && group.toolBeanNames().contains(beanName)) {
                    return true;
                }
            }
        }
        return false;
    }
}
