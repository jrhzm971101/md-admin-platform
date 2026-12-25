package com.md.agentplatform.server.controlplane.store;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.agent.entity.AgentRefEntity;
import com.md.agentplatform.model.agent.entity.AgentRuntimeEntity;
import com.md.agentplatform.model.agent.entity.AgentSubAgentEntity;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.channel.entity.ChannelBindingEntity;
import com.md.agentplatform.model.channel.entity.ChannelEntity;
import com.md.agentplatform.model.channel.model.ChannelDefinitionBundle;
import com.md.agentplatform.model.common.exception.ControlPlaneValidationException;
import com.md.agentplatform.model.resource.entity.McpServerEntity;
import com.md.agentplatform.model.resource.entity.PromptEntity;
import com.md.agentplatform.model.resource.entity.SkillMetaEntity;
import com.md.agentplatform.server.controlplane.store.mapper.AgentMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentSubAgentMapper;
import com.md.agentplatform.server.controlplane.store.mapper.McpServerMapper;
import com.md.agentplatform.server.controlplane.store.mapper.PromptMapper;
import com.md.agentplatform.server.controlplane.store.mapper.SkillMetaMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ToolGroupMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 控制面写入前的数据结构与引用校验；只读依赖，不写数据库。 */
final class ControlPlanePayloadValidator {

    private static final Logger log = LoggerFactory.getLogger(ControlPlanePayloadValidator.class);
    private static final Set<String> AGENT_TYPES = Set.of("REACT", "HARNESS");
    private static final Set<String> PERMISSION_MODES =
            Set.of("DEFAULT", "ACCEPT_EDITS", "EXPLORE", "BYPASS", "DONT_ASK");
    private static final Set<String> MCP_TRANSPORTS = Set.of("streamable", "sse", "stdio");
    private static final Set<String> DM_SCOPES =
            Set.of("MAIN", "PER_PEER", "PER_CHANNEL_PEER", "PER_ACCOUNT_CHANNEL_PEER");

    private final AgentMapper agentMapper;
    private final AgentSubAgentMapper subAgentMapper;
    private final ToolGroupMapper toolGroupMapper;
    private final PromptMapper promptMapper;
    private final McpServerMapper mcpMapper;
    private final SkillMetaMapper skillMetaMapper;

    ControlPlanePayloadValidator(
            AgentMapper agentMapper,
            AgentSubAgentMapper subAgentMapper,
            ToolGroupMapper toolGroupMapper,
            PromptMapper promptMapper,
            McpServerMapper mcpMapper,
            SkillMetaMapper skillMetaMapper) {
        this.agentMapper = agentMapper;
        this.subAgentMapper = subAgentMapper;
        this.toolGroupMapper = toolGroupMapper;
        this.promptMapper = promptMapper;
        this.mcpMapper = mcpMapper;
        this.skillMetaMapper = skillMetaMapper;
    }

    void validateAgentContent(AgentDefinitionBundle bundle) {
        AgentEntity agent = bundle == null ? null : bundle.getAgent();
        if (agent == null) {
            throw new ControlPlaneValidationException("agent 定义缺失（bundle.agent 为 null）");
        }
        List<String> problems = new ArrayList<>();
        String agentName = agent.getAgentName();
        if (isBlank(agentName)) problems.add("agent-name 不能为空");
        if (isBlank(agent.getDisplayName())) {
            problems.add("显示名不能为空（页面卡片标题用它，不填会显示成空白）");
        } else {
            agent.setDisplayName(agent.getDisplayName().trim());
        }
        if (isBlank(agent.getAgentType())) {
            problems.add("agent-type 不能为空（REACT | HARNESS）");
        } else if (!AGENT_TYPES.contains(agent.getAgentType().trim().toUpperCase(Locale.ROOT))) {
            problems.add("agent-type 只能是 REACT 或 HARNESS，收到: " + agent.getAgentType());
        } else {
            agent.setAgentType(agent.getAgentType().trim().toUpperCase(Locale.ROOT));
        }

        AgentRefEntity ref = bundle.getRef();
        if (ref != null) {
            String promptKey = ref.getPromptKey();
            if (!isBlank(promptKey) && promptMapper.selectById(promptKey) == null) {
                problems.add("prompt 不存在: " + promptKey);
            }
            for (String skill : nonNull(ref.getSkillNames())) {
                if (skillMetaMapper.selectById(skill) == null) {
                    problems.add("skill 不存在: " + skill);
                }
            }
            for (String mcp : nonNull(ref.getMcpNames())) {
                McpServerEntity server = mcpMapper.selectById(mcp);
                if (server == null) {
                    problems.add("MCP 不存在: " + mcp);
                } else if (!Boolean.TRUE.equals(server.getEnabled())) {
                    problems.add("MCP 已停用: " + mcp);
                }
            }
        }

        AgentRuntimeEntity runtime = bundle.getRuntime();
        if (runtime != null) {
            String mode = runtime.getPermissionMode();
            if (isBlank(mode)) {
                runtime.setPermissionMode("BYPASS");
            } else {
                String normalized = mode.trim().toUpperCase(Locale.ROOT);
                if (!PERMISSION_MODES.contains(normalized)) {
                    problems.add("permission-mode 非法，可选值: " + PERMISSION_MODES);
                } else {
                    runtime.setPermissionMode(normalized);
                }
            }
        }

        LinkedHashSet<String> toolGroupKeys = new LinkedHashSet<>();
        for (String rawKey : nonNull(bundle.getToolGroupKeys())) {
            if (isBlank(rawKey)) {
                problems.add("工具组键不能为空");
                continue;
            }
            String groupKey = rawKey.trim();
            if (!toolGroupKeys.add(groupKey)) {
                problems.add("工具组重复绑定: " + groupKey);
                continue;
            }
            if (toolGroupMapper.selectById(groupKey) == null) {
                problems.add("工具组不存在: " + groupKey);
            }
        }
        bundle.setToolGroupKeys(new ArrayList<>(toolGroupKeys));

        Set<String> declared = new HashSet<>();
        boolean cycleReported = false;
        for (AgentSubAgentEntity sub : nonNull(bundle.getSubAgents())) {
            String subName = sub.getSubName();
            if (isBlank(subName)) {
                problems.add("子 agent 缺少 sub-name");
                continue;
            }
            if (subName.equals(agentName)) {
                problems.add("子 agent 不允许自引用: " + agentName);
            }
            if (!declared.add(subName)) {
                problems.add("子 agent 重复声明: " + subName);
                continue;
            }
            if (Boolean.TRUE.equals(sub.getRemote())) {
                if (isBlank(sub.getUrl())) {
                    problems.add("远程子 agent 缺少 url: " + subName);
                }
                continue;
            }
            AgentEntity subAgent = agentMapper.selectById(subName);
            if (subAgent == null) {
                problems.add("子 agent 不存在: " + subName);
            } else if (!cycleReported && reachesAgent(agentName, subName, new HashSet<>())) {
                problems.add("子 agent 引用形成循环: " + agentName + " → " + subName);
                cycleReported = true;
            }
        }
        if (!problems.isEmpty()) {
            throw new ControlPlaneValidationException(problems);
        }
    }

    void validatePrompt(PromptEntity prompt) {
        if (prompt == null || isBlank(prompt.getPromptKey())) {
            throw new ControlPlaneValidationException("prompt-key 不能为空");
        }
        List<String> problems = new ArrayList<>();
        if (isBlank(prompt.getDisplayName())) {
            problems.add("显示名不能为空（页面卡片标题用它，不填会显示成空白）");
        } else {
            prompt.setDisplayName(prompt.getDisplayName().trim());
        }
        if (!problems.isEmpty()) {
            throw new ControlPlaneValidationException(problems);
        }
        if (isBlank(prompt.getBody())) {
            log.warn("prompt {} 的正文为空 —— 引用它的 agent 将拿到空的系统提示词", prompt.getPromptKey());
        }
    }

    void validateMcp(McpServerEntity server) {
        if (server == null || isBlank(server.getServerName())) {
            throw new ControlPlaneValidationException("server-name 不能为空");
        }
        List<String> problems = new ArrayList<>();
        if (isBlank(server.getDisplayName())) {
            problems.add("显示名不能为空（页面卡片标题用它，不填会显示成空白）");
        } else {
            server.setDisplayName(server.getDisplayName().trim());
        }
        String transport = server.getTransport();
        if (isBlank(transport)) {
            if (isBlank(server.getUrl()) && isBlank(server.getCommand())) {
                problems.add("MCP 至少要给 url（远端）或 command（stdio）之一");
            }
        } else {
            String normalized = transport.trim().toLowerCase(Locale.ROOT);
            if (!MCP_TRANSPORTS.contains(normalized)) {
                problems.add("transport 只能是 streamable / sse / stdio，收到: " + transport);
            } else {
                server.setTransport(normalized);
                if (!"stdio".equals(normalized) && isBlank(server.getUrl())) {
                    problems.add("transport=" + normalized + " 时必须给 url");
                }
            }
        }
        if (server.getEnabled() == null) {
            server.setEnabled(Boolean.TRUE);
        }
        if (!problems.isEmpty()) {
            throw new ControlPlaneValidationException(problems);
        }
    }

    void validateSkill(SkillMetaEntity meta, String skillContent) {
        if (meta == null || isBlank(meta.getSkillName())) {
            throw new ControlPlaneValidationException("skill-name 不能为空");
        }
        List<String> problems = new ArrayList<>();
        if (isBlank(meta.getDisplayName())) {
            problems.add("显示名不能为空（页面卡片标题用它，不填会显示成空白）");
        } else {
            meta.setDisplayName(meta.getDisplayName().trim());
        }
        if (isBlank(meta.getDescription())) {
            problems.add("skill 描述不能为空（官方内容表该列 NOT NULL，框架要用它拼技能提示词）");
        }
        if (isBlank(skillContent)) {
            problems.add("skill 正文不能为空");
        }
        if (meta.getEnabled() == null) {
            meta.setEnabled(Boolean.TRUE);
        }
        if (!problems.isEmpty()) {
            throw new ControlPlaneValidationException(problems);
        }
    }

    void validateChannel(ChannelDefinitionBundle bundle) {
        if (bundle == null || bundle.channel() == null) {
            throw new ControlPlaneValidationException("渠道内容不能为空");
        }
        ChannelEntity channel = bundle.channel();
        List<String> problems = new ArrayList<>();
        if (isBlank(channel.getChannelId())) problems.add("channel-id 不能为空");
        if (isBlank(channel.getDisplayName())) {
            problems.add("显示名不能为空（页面列表首列用它，不填会显示成空白）");
        } else {
            channel.setDisplayName(channel.getDisplayName().trim());
        }
        if (isBlank(channel.getChannelType())) {
            problems.add("channel-type 不能为空（wecom / feishu ...，决定用哪个适配器装配）");
        }
        if (channel.getEnabled() == null) channel.setEnabled(Boolean.TRUE);
        if (!isBlank(channel.getDmScope())
                && !DM_SCOPES.contains(channel.getDmScope().trim().toUpperCase(Locale.ROOT))) {
            problems.add("dm-scope 只能是 " + DM_SCOPES + " 之一，收到: " + channel.getDmScope());
        }
        if (!isBlank(channel.getDefaultAgentId())
                && agentMapper.selectById(channel.getDefaultAgentId()) == null) {
            problems.add("默认 agent 不存在: " + channel.getDefaultAgentId());
        }
        int index = 0;
        for (ChannelBindingEntity binding : bundle.bindings()) {
            index++;
            String where = "第 " + index + " 条绑定";
            if (binding == null) {
                problems.add(where + "是空的");
                continue;
            }
            if (isBlank(binding.getAgentId())) {
                problems.add(where + " 没写 agent");
            } else if (agentMapper.selectById(binding.getAgentId()) == null) {
                problems.add(where + " 指向的 agent 不存在: " + binding.getAgentId());
            }
            if (isBlank(binding.getPeer()) && isBlank(binding.getParentPeer())
                    && isBlank(binding.getGuild()) && isBlank(binding.getTeam())
                    && isBlank(binding.getAccount()) && isBlank(binding.getChannel())) {
                problems.add(where + " 没有任何匹配条件"
                        + "（peer / parent-peer / guild / team / account / channel 至少填一个），这条规则永远不会命中");
            }
            if (!isBlank(binding.getSessionScope())
                    && !DM_SCOPES.contains(binding.getSessionScope().trim().toUpperCase(Locale.ROOT))) {
                problems.add(where + " 的 session-scope 只能是 " + DM_SCOPES + " 之一，收到: "
                        + binding.getSessionScope());
            }
        }
        if (!problems.isEmpty()) {
            throw new ControlPlaneValidationException(problems);
        }
    }

    private boolean reachesAgent(String target, String current, Set<String> visited) {
        if (target.equals(current)) return true;
        if (isBlank(current) || !visited.add(current)) return false;
        List<AgentSubAgentEntity> rows = subAgentMapper.selectList(
                Wrappers.<AgentSubAgentEntity>lambdaQuery()
                        .eq(AgentSubAgentEntity::getAgentName, current));
        for (AgentSubAgentEntity nested : nonNull(rows)) {
            if (!Boolean.TRUE.equals(nested.getRemote())
                    && reachesAgent(target, nested.getSubName(), visited)) {
                return true;
            }
        }
        return false;
    }

    private static <T> List<T> nonNull(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
