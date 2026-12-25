package com.md.agentplatform.server.controlplane.store;

import com.md.agentplatform.model.common.exception.ControlPlaneValidationException;

import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.channel.model.ChannelDefinitionBundle;
import com.md.agentplatform.model.channel.model.ChannelSnapshot;
import com.md.agentplatform.model.resource.model.SkillSnapshot;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.agent.entity.AgentMemoryEntity;
import com.md.agentplatform.model.agent.entity.AgentRefEntity;
import com.md.agentplatform.model.agent.entity.AgentRuntimeEntity;
import com.md.agentplatform.model.agent.entity.AgentSubAgentEntity;
import com.md.agentplatform.model.agent.entity.AgentToolGroupEntity;
import com.md.agentplatform.model.agent.entity.AgentWorkspaceEntity;
import com.md.agentplatform.model.channel.entity.ChannelBindingEntity;
import com.md.agentplatform.model.channel.entity.ChannelEntity;
import com.md.agentplatform.model.common.persistence.GovernedRow;
import com.md.agentplatform.model.resource.entity.McpServerEntity;
import com.md.agentplatform.model.resource.entity.ModelEntity;
import com.md.agentplatform.model.resource.entity.PromptEntity;
import com.md.agentplatform.model.resource.entity.ResourceVersionEntity;
import com.md.agentplatform.model.resource.entity.SkillMetaEntity;
import com.md.agentplatform.model.workflow.entity.WorkflowEntity;
import com.md.agentplatform.model.workflow.entity.WorkflowNodeRefEntity;
import com.md.agentplatform.server.controlplane.store.mapper.AgentMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentMemoryMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentRefMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentRuntimeMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentSubAgentMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentToolGroupMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentWorkspaceMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ChannelBindingMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ChannelMapper;
import com.md.agentplatform.server.controlplane.store.mapper.McpServerMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ModelMapper;
import com.md.agentplatform.server.controlplane.store.mapper.PromptMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ResourceVersionMapper;
import com.md.agentplatform.server.controlplane.store.mapper.SkillMetaMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ToolGroupMapper;
import com.md.agentplatform.server.controlplane.store.mapper.WorkflowMapper;
import com.md.agentplatform.server.controlplane.store.mapper.WorkflowNodeRefMapper;
import com.md.agentplatform.model.workflow.model.WorkflowNodeType;
import com.md.agentplatform.model.workflow.model.WorkflowSpec;
import com.md.agentplatform.server.workflow.WorkflowValidator;
import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * {@link ControlPlaneStore} 的 MySQL 实现（MyBatis-Plus）。
 *
 * <p>本类只保留事务门面、发布/回滚编排和少量跨领域查询；Agent、渠道、模型、工作流、
 * 写入校验与版本快照分别由同包职责组件处理，避免再次长成单个上帝类。
 *
 * <h2>一、这个类只做三件事</h2>
 * 行模型的读写、聚合的整体替换、以及"引用完整性"这一条事务内校验。
 * <b>不做</b>领域对象转换（那是 {@code AgentDefinitionResolver} 的事）、
 * <b>不做</b> HTTP 状态码翻译（那是控制器的事）、
 * <b>不做</b>热装配（那是 {@code AgentManager} 的事）。
 * 边界这么划的原因：存储层要能脱离 Spring 容器、脱离 Nacos、脱离模型 API 单独跑起来测试
 * （见 {@code MyBatisControlPlaneStoreIT}），一旦掺进任何一个是它的下游，这个测试就搭不起来了。
 *
 * <h2>二、"整体替换"为什么是先删后插，而不是 updateById</h2>
 * MyBatis-Plus 的 {@code updateById} 默认策略是 <b>只更新非 null 字段</b>
 * （{@code FieldStrategy.NOT_NULL}）。于是页面上「把描述删空 → 保存」会静默失效：
 * 页面上描述没了，库里还留着旧值，下次打开又冒出来 —— 而且没有任何报错。
 * 三种解法里：
 * <ul>
 *   <li>给每个可空列标 {@code updateStrategy = FieldStrategy.ALWAYS} ——
 *       要覆盖 7 张表几十个列，且"哪个列允许清空"变成散落在实体注解里的隐式约定；</li>
 *   <li>拼 {@code LambdaUpdateWrapper} 逐列 {@code .set()} —— 每张表十几行，列名有两个维护点；</li>
 *   <li><b>事务内先删后插</b> —— 一行代码，语义是"提交什么就存什么"。</li>
 * </ul>
 * 选第三种。它唯一的代价是自增主键会涨（子 agent 表），以及删/插之间有一瞬间行不存在 ——
 * 但后者在事务里对外不可见（其他连接在提交前读到的仍是旧行），因此没有风险。
 * <b>注意</b>：正因为先删后插，传入的实体必须是"完整内容"，
 * 调用方不能只想改一列就丢一个残缺对象进来（控制面是整表单提交，天然满足）。
 *
 * <p>例外：{@code publish} 走的仍是 {@code updateById}。因为它"先读行、改两个状态字段、再写回"，
 * 手里拿的就是完整旧行，没有清空字段的意图 —— 只改状态不该重写全表。
 *
 * <h2>三、事务怎么进来的</h2>
 * 本类由 {@code ControlPlaneStoreConfig} 手工 {@code new} 成 Bean，
 * {@code @Transactional} 依然生效（Spring 对容器内的 Bean 生成代理，与是否手工 new 无关）。
 * 但有一条必须遵守：<b>事务方法不能被同类内部调用</b> —— 那样走的是 this，绕过代理，注解形同虚设。
 * 所以这里的私有辅助方法（{@code replaceAgentRows} 等）刻意不标 {@code @Transactional}，
 * 它们由已经开启事务的公开方法调用，共享同一个事务。
 *
 * <h2>四、与官方 skill 仓库共存</h2>
 * skill 内容在另一个 schema，由官方 {@link AgentSkillRepository} 自己开连接、自己管事务
 * （见设计文档 §10.2 的已知缺口）。本类对它只做两件事：转发读写、维持"先内容后 meta"的顺序。
 * 两者<b>不共享事务</b>是既定事实，不是遗漏。
 */
public class MyBatisControlPlaneStore implements ControlPlaneStore {

    private static final Logger log = LoggerFactory.getLogger(MyBatisControlPlaneStore.class);

    /** 官方 skill 内容表的 source 标记：由后端补固定值，页面只填名称与描述（决策 D14）。 */
    private static final String SKILL_SOURCE = "control-plane";

    /** 合法的 agent 类型。这里写字面量而不是引用 {@code AgentDefinition.Type}，是为了不让存储层依赖装配层的类。 */
    private static final Set<String> AGENT_TYPES = Set.of("REACT", "HARNESS");
    private static final Set<String> PERMISSION_MODES =
            Set.of("DEFAULT", "ACCEPT_EDITS", "EXPLORE", "BYPASS", "DONT_ASK");

    /** 合法的 MCP 传输方式，对齐官方 {@code McpServerConfig}。stdio 可存但运行期拒绝，详见 DDL 注释。 */
    private static final Set<String> MCP_TRANSPORTS = Set.of("streamable", "sse", "stdio");

    /**
     * 合法的单聊会话范围，取值与官方 {@code DmScope} 枚举逐字相同。
     *
     * <p>这里写字面量而不是引用官方枚举，与 {@link #AGENT_TYPES} 同一个理由：
     * 存储层不该依赖装配层的类。代价是官方将来新增一个 scope 时这里要跟着加 ——
     * 但那种情况下更危险的是"库里存了一个官方不认识的 scope"，
     * 路由期会直接抛异常，宁可在这里先拦住。
     */
    private static final Set<String> DM_SCOPES =
            Set.of("MAIN", "PER_PEER", "PER_CHANNEL_PEER", "PER_ACCOUNT_CHANNEL_PEER");

    private final AgentMapper agentMapper;
    private final AgentRefMapper refMapper;
    private final AgentRuntimeMapper runtimeMapper;
    private final AgentMemoryMapper memoryMapper;
    private final AgentWorkspaceMapper workspaceMapper;
    private final AgentSubAgentMapper subAgentMapper;
    private final AgentToolGroupMapper agentToolGroupMapper;
    private final ToolGroupMapper toolGroupMapper;
    private final PromptMapper promptMapper;
    private final McpServerMapper mcpMapper;
    /** 模型表（md_model）：CRUD + 引用反查（见 {@link ModelMapper}）。 */
    private final ModelMapper modelMapper;
    private final SkillMetaMapper skillMetaMapper;
    private final ResourceVersionMapper versionMapper;
    private final AgentSkillRepository skillRepository;
    private final ChannelMapper channelMapper;
    private final ChannelBindingMapper channelBindingMapper;

    /** 工作流定义主表（第六类受治理资源）。 */
    private final WorkflowMapper workflowMapper;

    /**
     * 工作流节点引用投影 —— 只在发布时写。
     *
     * <p>反查「删掉 agent X 会毁掉哪些已发布的流程」靠它，理由见 WorkflowNodeRefMapper 的类注释。
     */
    private final WorkflowNodeRefMapper workflowNodeRefMapper;

    /**
     * 工作流定义校验器。
     *
     * <p>它被注入到这里、而不是只被控制器调用：发布是「把一棵图放上线」的唯一入口，
     * 校验必须<b>贴着发布</b>做。放在控制器上的话，别的调用方（测试、将来的导入器）
     * 绕过接口就能把未校验的图发布出去，而页面上看不出任何区别。
     */
    private final WorkflowValidator workflowValidator;
    private final ControlPlanePayloadValidator payloadValidator;
    private final ControlPlaneSnapshotStore snapshots;
    private final WorkflowControlPlaneStore workflows;
    private final ChannelControlPlaneStore channels;
    private final AgentControlPlaneStore agents;
    private final ModelControlPlaneStore models;

    public MyBatisControlPlaneStore(AgentMapper agentMapper, AgentRefMapper refMapper,
                                    AgentRuntimeMapper runtimeMapper, AgentMemoryMapper memoryMapper,
                                    AgentWorkspaceMapper workspaceMapper, AgentSubAgentMapper subAgentMapper,
                                    AgentToolGroupMapper agentToolGroupMapper, ToolGroupMapper toolGroupMapper,
                                    PromptMapper promptMapper, McpServerMapper mcpMapper,
                                    ModelMapper modelMapper,
                                    SkillMetaMapper skillMetaMapper, ResourceVersionMapper versionMapper,
                                    AgentSkillRepository skillRepository,
                                    ChannelMapper channelMapper, ChannelBindingMapper channelBindingMapper,
                                    WorkflowMapper workflowMapper,
                                    WorkflowNodeRefMapper workflowNodeRefMapper,
                                    WorkflowValidator workflowValidator) {
        this.agentMapper = agentMapper;
        this.refMapper = refMapper;
        this.runtimeMapper = runtimeMapper;
        this.memoryMapper = memoryMapper;
        this.workspaceMapper = workspaceMapper;
        this.subAgentMapper = subAgentMapper;
        this.agentToolGroupMapper = agentToolGroupMapper;
        this.toolGroupMapper = toolGroupMapper;
        this.promptMapper = promptMapper;
        this.mcpMapper = mcpMapper;
        this.modelMapper = modelMapper;
        this.skillMetaMapper = skillMetaMapper;
        this.versionMapper = versionMapper;
        this.skillRepository = skillRepository;
        this.channelMapper = channelMapper;
        this.channelBindingMapper = channelBindingMapper;
        this.workflowMapper = workflowMapper;
        this.workflowNodeRefMapper = workflowNodeRefMapper;
        this.workflowValidator = workflowValidator;
        this.payloadValidator = new ControlPlanePayloadValidator(
                agentMapper, subAgentMapper, toolGroupMapper,
                promptMapper, mcpMapper, skillMetaMapper);
        this.snapshots = new ControlPlaneSnapshotStore(versionMapper);
        this.workflows = new WorkflowControlPlaneStore(
                workflowMapper, workflowNodeRefMapper, agentMapper,
                versionMapper, workflowValidator, snapshots);
        this.channels = new ChannelControlPlaneStore(
                channelMapper, channelBindingMapper, versionMapper, payloadValidator);
        this.agents = new AgentControlPlaneStore(
                agentMapper, refMapper, runtimeMapper, memoryMapper,
                workspaceMapper, subAgentMapper, agentToolGroupMapper,
                versionMapper, payloadValidator);
        this.models = new ModelControlPlaneStore(modelMapper, versionMapper);
    }

    // ==================================================================================
    // 一、agent 定义（装配期读）
    // ==================================================================================

    @Override
    public List<AgentEntity> listAgents() {
        return agents.list();
    }

    @Override
    public AgentEntity findAgent(String agentName) {
        return agents.find(agentName);
    }

    @Override
    public AgentDefinitionBundle loadAgentBundle(String agentName) {
        return agents.loadBundle(agentName);
    }

    @Override
    public List<AgentDefinitionBundle> loadAllAgentBundles() {
        return agents.loadAllBundles();
    }

    // ==================================================================================
    // 二、agent 写
    // ==================================================================================

    @Override
    @Transactional
    public boolean createAgent(AgentDefinitionBundle bundle, String operator) {
        return agents.create(bundle, operator);
    }

    @Override
    @Transactional
    public boolean saveAgent(AgentDefinitionBundle bundle, String operator) {
        return agents.save(bundle, operator);
    }

    @Override
    @Transactional
    public void deleteAgent(String agentName) {
        agents.delete(agentName);
    }

    /**
     * 删除某个资源的全部版本快照，返回删除行数。
     *
     * <p>为什么"删资源"要连快照一起删：快照的用途是<b>回滚</b>，而资源没了就无从回滚，
     * 留着只会产生一个诡异现象 —— 用同一个名字新建资源后，版本历史里冒出上一世的 v1~v5，
     * 点回滚还能把旧内容"复活"。
     *
     * <p>代价是审计历史随之消失。若将来需要版本审计，正确做法是把它做成不可删的审计表
     * （或者把删除改成软删），而不是在回滚语义里夹带审计语义。
     */
    private int deleteVersionsOf(ResourceType type, String name) {
        return versionMapper.delete(Wrappers.<ResourceVersionEntity>lambdaQuery()
                .eq(ResourceVersionEntity::getResourceType, type.name())
                .eq(ResourceVersionEntity::getResourceName, name));
    }

    // ==================================================================================
    // 私有：校验
    // ==================================================================================

    static void validateAgentTypeTransition(
            String existingType,
            String incomingType,
            AgentDefinitionBundle bundle) {
        AgentControlPlaneStore.validateAgentTypeTransition(existingType, incomingType, bundle);
    }

    /** null 安全的集合遍历：调用方不必在每个循环前写一遍 List.of() 兜底。 */
    private static <T> List<T> nonNull(List<T> list) {
        return list == null ? List.of() : list;
    }

    /**
     * 回滚时决定这一行的展示名：快照里的 &gt; 当前行里的 &gt; 标识列兜底。
     *
     * <p>为什么要专门兜这一下：快照记录的是<b>内容</b>，而展示名是纯展示口径。
     * display_name 是 2026-09-22 才加的列，此前写下的快照里根本没有这个字段 ——
     * 直接 {@code insert} 会把它写成 NULL（库列是 NOT NULL，直接报错），
     * 就算列允许为空，也等于"回滚内容"顺手把用户后来改好的名字抹掉了，
     * 而这两件事在页面上完全看不出关联。三选一兜底保证结果永远非空。
     */
    private static String pickDisplayName(String fromSnapshot, String fromCurrent, String identifier) {
        if (!isBlank(fromSnapshot)) {
            return fromSnapshot.trim();
        }
        if (!isBlank(fromCurrent)) {
            return fromCurrent.trim();
        }
        return identifier;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    // ==================================================================================
    // 三、Prompt
    // ==================================================================================

    @Override
    public List<PromptEntity> listPrompts() {
        return promptMapper.selectList(Wrappers.<PromptEntity>lambdaQuery()
                .orderByDesc(PromptEntity::getUpdatedAtMs)
                .orderByAsc(PromptEntity::getPromptKey));
    }

    @Override
    public PromptEntity findPrompt(String promptKey) {
        return isBlank(promptKey) ? null : promptMapper.selectById(promptKey);
    }

    @Override
    @Transactional
    public boolean createPrompt(PromptEntity prompt, String operator) {
        payloadValidator.validatePrompt(prompt);
        return insertGovernedRow(prompt, prompt.getPromptKey(), promptMapper, "prompt", operator);
    }

    @Override
    @Transactional
    public boolean savePrompt(PromptEntity prompt, String operator) {
        payloadValidator.validatePrompt(prompt);
        return replaceGovernedRow(prompt, prompt.getPromptKey(), promptMapper, "prompt", operator);
    }

    @Override
    @Transactional
    public void deletePrompt(String promptKey) {
        if (isBlank(promptKey)) {
            return;
        }
        promptMapper.deleteById(promptKey);
        int snapshots = deleteVersionsOf(ResourceType.PROMPT, promptKey);
        log.info("控制面删除 prompt: {}（含 {} 份版本快照）", promptKey, snapshots);
    }

    // ==================================================================================
    // 四、MCP 服务端
    // ==================================================================================

    @Override
    public List<McpServerEntity> listMcpServers() {
        return mcpMapper.selectList(Wrappers.<McpServerEntity>lambdaQuery()
                .orderByDesc(McpServerEntity::getUpdatedAtMs)
                .orderByAsc(McpServerEntity::getServerName));
    }

    @Override
    public McpServerEntity findMcpServer(String serverName) {
        return isBlank(serverName) ? null : mcpMapper.selectById(serverName);
    }

    @Override
    @Transactional
    public boolean createMcpServer(McpServerEntity server, String operator) {
        payloadValidator.validateMcp(server);
        return insertGovernedRow(server, server.getServerName(), mcpMapper, "MCP", operator);
    }

    @Override
    @Transactional
    public boolean saveMcpServer(McpServerEntity server, String operator) {
        payloadValidator.validateMcp(server);
        return replaceGovernedRow(server, server.getServerName(), mcpMapper, "MCP", operator);
    }

    @Override
    @Transactional
    public void deleteMcpServer(String serverName) {
        if (isBlank(serverName)) {
            return;
        }
        mcpMapper.deleteById(serverName);
        int snapshots = deleteVersionsOf(ResourceType.MCP, serverName);
        log.info("控制面删除 MCP: {}（含 {} 份版本快照）", serverName, snapshots);
    }

    // ==================================================================================
    // 五、Skill（内容在官方表，治理在 md_skill_meta）
    // ==================================================================================

    @Override
    public List<SkillMetaEntity> listSkillMetas() {
        return skillMetaMapper.selectList(Wrappers.<SkillMetaEntity>lambdaQuery()
                .orderByDesc(SkillMetaEntity::getUpdatedAtMs)
                .orderByAsc(SkillMetaEntity::getSkillName));
    }

    @Override
    public SkillMetaEntity findSkillMeta(String skillName) {
        return isBlank(skillName) ? null : skillMetaMapper.selectById(skillName);
    }

    @Override
    public AgentSkill findSkillContent(String skillName) {
        // 官方 getSkill 对不存在的名字抛 IllegalArgumentException，这里先判存在，
        // 把"没有"统一成 null —— 调用方（页面详情、发布前的漂移检查）不该靠捕获异常来判断存在性。
        if (isBlank(skillName) || !skillRepository.skillExists(skillName)) {
            return null;
        }
        return skillRepository.getSkill(skillName);
    }

    @Override
    public List<String> listSkillContentNames() {
        return skillRepository.getAllSkillNames();
    }

    @Override
    @Transactional
    public boolean createSkill(SkillMetaEntity meta, String skillContent, Map<String, String> resources,
                               String operator) {
        payloadValidator.validateSkill(meta, skillContent);
        String skillName = meta.getSkillName();
        if (skillMetaMapper.selectById(skillName) != null) {
            return false;
        }
        // 顺序固定：先内容、后 meta（理由见接口注释第五节）。
        writeSkillContent(skillName, meta.getDescription(), skillContent, resources);
        meta.initGovernance(operator, System.currentTimeMillis());
        skillMetaMapper.insert(meta);
        log.info("控制面新建 skill: {} 附属文件 {} 个 operator={}", skillName, sizeOf(resources), operator);
        return true;
    }

    @Override
    @Transactional
    public boolean saveSkill(SkillMetaEntity meta, String skillContent, Map<String, String> resources,
                             String operator) {
        payloadValidator.validateSkill(meta, skillContent);
        String skillName = meta.getSkillName();
        SkillMetaEntity existing = skillMetaMapper.selectById(skillName);
        if (existing == null) {
            return false;
        }
        writeSkillContent(skillName, meta.getDescription(), skillContent, resources);
        meta.advanceDraft(existing, operator, System.currentTimeMillis());
        if (meta.getEnabled() == null) {
            meta.setEnabled(existing.getEnabled());
        }
        // meta 与 prompt / mcp 一样走先删后插：description 允许被清空吗？不允许（NOT NULL），
        // 但 display_name / biz_tags 允许，所以这一步仍是必要的。
        skillMetaMapper.deleteById(skillName);
        skillMetaMapper.insert(meta);
        log.info("控制面保存 skill 草稿: {} → v{} status={} operator={}", skillName, meta.getVersion(),
                meta.getStatus(), operator);
        return true;
    }

    @Override
    @Transactional
    public void deleteSkill(String skillName) {
        if (isBlank(skillName)) {
            return;
        }
        // 先删内容再删 meta：反过来的话，若内容删除失败，会留下一个"控制面看不见、框架还挂着"的 skill，
        // 而按本顺序最坏情况是"meta 还在、内容没了"，页面上表现为读取报错，是能被发现的。
        if (skillRepository.skillExists(skillName) && !skillRepository.delete(skillName)) {
            log.warn("官方 skill 仓库删除返回 false（内容可能未删干净）: {}", skillName);
        }
        skillMetaMapper.deleteById(skillName);
        int snapshots = deleteVersionsOf(ResourceType.SKILL, skillName);
        log.info("控制面删除 skill: {}（官方内容 + meta + {} 份版本快照）", skillName, snapshots);
    }

    // ==================================================================================
    // 私有：资源写入辅助（prompt / mcp / skill-meta 共用）
    // ==================================================================================

    /**
     * 新建四类资源主表的通用逻辑（agent 除外 —— 它的内容散在 7 张表，见 {@link #replaceAgentRows}）。
     *
     * <p>泛型上界是 {@link GovernedRow}，因此这里的"初始化治理字段"与四张表是同一份代码，
     * 不存在"某张表忘了把 version 置 1"的可能。
     */
    private <T extends GovernedRow> boolean insertGovernedRow(T row, String key, BaseMapper<T> mapper,
                                                              String label, String operator) {
        if (mapper.selectById(key) != null) {
            return false;
        }
        row.initGovernance(operator, System.currentTimeMillis());
        mapper.insert(row);
        log.info("控制面新建 {}: {} operator={}", label, key, operator);
        return true;
    }

    /** 保存四类资源主表的草稿（整体替换 + version 推进）。 */
    private <T extends GovernedRow> boolean replaceGovernedRow(T row, String key, BaseMapper<T> mapper,
                                                               String label, String operator) {
        T existing = mapper.selectById(key);
        if (existing == null) {
            return false;
        }
        row.advanceDraft(existing, operator, System.currentTimeMillis());
        // 先删后插而不是 updateById：见类注释第二节（清空字段必须能落库）。
        mapper.deleteById(key);
        mapper.insert(row);
        log.info("控制面保存 {} 草稿: {} → v{} status={} operator={}", label, key, row.getVersion(),
                row.getStatus(), operator);
        return true;
    }

    /**
     * 写官方 skill 内容表。
     *
     * <p>{@code overwrite=true} 是必须的：官方 {@code save()} 在 overwrite=false 时会先检查同名是否已存在，
     * 存在就抛 {@code IllegalStateException}。那是给"只允许新增"的场景设计的，
     * 而控制面的"保存草稿"本来就是覆盖语义。
     *
     * <p>这次写入<b>不在本类的事务里</b>（官方实现自己 getConnection + setAutoCommit(false) + commit），
     * 是设计文档 §10.2 记录的已知缺口，不是遗漏。
     */
    private void writeSkillContent(String skillName, String description, String skillContent,
                                   Map<String, String> resources) {
        AgentSkill skill = AgentSkill.builder()
                .name(skillName)
                .description(description)
                .skillContent(skillContent)
                .resources(resources == null ? Map.of() : resources)
                .source(SKILL_SOURCE)
                .build();
        if (!skillRepository.save(List.of(skill), true)) {
            // save 返回 false 只可能是"仓库只读"或"列表为空"，两者都属于配置/代码问题而非用户输入问题。
            throw new IllegalStateException("官方 skill 仓库写入失败（仓库只读或内容为空）: " + skillName);
        }
    }

    private static int sizeOf(Map<String, String> map) {
        return map == null ? 0 : map.size();
    }

    // ==================================================================================
    // 六、渠道（md_channel + md_channel_binding）
    // ==================================================================================

    @Override
    public List<ChannelEntity> listChannels() {
        return channels.list();
    }

    @Override
    public ChannelEntity findChannel(String channelId) {
        return channels.find(channelId);
    }

    @Override
    public ChannelDefinitionBundle loadChannelBundle(String channelId) {
        return channels.loadBundle(channelId);
    }

    @Override
    public List<ChannelDefinitionBundle> loadAllChannelBundles() {
        return channels.loadAllBundles();
    }

    @Override
    @Transactional
    public boolean createChannel(ChannelDefinitionBundle bundle, String operator) {
        return channels.create(bundle, operator);
    }

    @Override
    @Transactional
    public boolean saveChannel(ChannelDefinitionBundle bundle, String operator) {
        return channels.save(bundle, operator);
    }

    @Override
    @Transactional
    public void deleteChannel(String channelId) {
        channels.delete(channelId);
    }

    @Override
    public List<String> findReferencingChannels(String agentName) {
        return channels.findReferencing(agentName);
    }

    /**
     * 渠道校验 —— 一次把问题列全（与 {@link #validateMcp} 同风格）。
     *
     * <p>拦三类"必然出问题"的输入：
     * <ol>
     *   <li><b>名称/类型为空</b>：没有类型就选不出适配器，运行时只能跳过这个渠道，
     *       而现象是"渠道列表里明明有它、消息却进不来"，排查成本很高；</li>
     *   <li><b>绑定是死规则</b>：官方 {@code ChannelRouter} 的七层匹配都要求对应字段非空，
     *       一条 peer / parent-peer / guild / team / account / channel 全空的绑定永远不会命中，
     *       但在页面上它和一条能用的规则长得一模一样；</li>
     *   <li><b>绑定指向不存在的 agent</b>：消息会路由到一个注册表里没有的名字，
     *       报错点落在 {@code AgentManager.stream}，离真正的原因（agent 名拼错了）很远。</li>
     * </ol>
     *
     * <p><b>凭据是否齐全不在这里校验</b>（比如企微没填 botId）—— 那是各渠道类型的知识，
     * 属于装配层的 {@code ChannelValidator}。存储层认识 type 的具体含义，
     * 就意味着"加一个平台要改存储层"，那是这次重构要消灭的东西。
     */
    // ==================================================================================
    // 七、模型（md_model）
    // ==================================================================================

    @Override
    public List<ModelEntity> listModels() {
        return models.list();
    }

    @Override
    public ModelEntity findModel(String modelKey) {
        return models.find(modelKey);
    }

    @Override
    @Transactional
    public boolean createModel(ModelEntity model, String operator) {
        return models.create(model, operator);
    }

    @Override
    @Transactional
    public boolean saveModel(ModelEntity model, String operator) {
        return models.save(model, operator);
    }

    @Override
    @Transactional
    public void deleteModel(String modelKey) {
        models.delete(modelKey);
    }

    // ==================================================================================
    // 八、发布 / 回滚 / 版本 / 引用（受治理资源共用）
    // ==================================================================================

    @Override
    @Transactional
    public void publish(ResourceType type, String name, String operator, String changeNote) {
        long now = System.currentTimeMillis();
        switch (type) {
            case PROMPT -> {
                PromptEntity row = requireRow(promptMapper.selectById(name), type, name);
                row.markPublished(now, operator);
                promptMapper.updateById(row);
                writeSnapshot(type, name, row.getVersion(), row, changeNote, operator, now);
            }
            case MCP -> {
                McpServerEntity row = requireRow(mcpMapper.selectById(name), type, name);
                row.markPublished(now, operator);
                mcpMapper.updateById(row);
                writeSnapshot(type, name, row.getVersion(), row, changeNote, operator, now);
            }
            case SKILL -> {
                SkillMetaEntity meta = requireRow(skillMetaMapper.selectById(name), type, name);
                if (!skillRepository.skillExists(name)) {
                    // meta 有、内容没了 —— 设计文档 §10.7 说的漂移。放行的话，引用它的 agent
                    // 会在热装配时缺技能，报错点离真正的原因很远，所以在这里拦住。
                    throw new ControlPlaneValidationException(
                            "skill 内容缺失（官方内容表里没有 " + name + "），无法发布");
                }
                AgentSkill content = skillRepository.getSkill(name);
                meta.markPublished(now, operator);
                skillMetaMapper.updateById(meta);
                writeSnapshot(type, name, meta.getVersion(),
                        new SkillSnapshot(meta, content.getDescription(), content.getSkillContent(),
                                content.getResources()),
                        changeNote, operator, now);
            }
            case AGENT -> {
                AgentDefinitionBundle bundle = requireRow(loadAgentBundle(name), type, name);
                bundle.getAgent().markPublished(now, operator);
                agentMapper.updateById(bundle.getAgent());
                writeSnapshot(type, name, bundle.getAgent().getVersion(), bundle, changeNote, operator, now);
            }
            case CHANNEL -> {
                ChannelDefinitionBundle bundle = requireRow(loadChannelBundle(name), type, name);
                bundle.channel().markPublished(now, operator);
                channelMapper.updateById(bundle.channel());
                // 快照存 ChannelSnapshot 而不是 bundle：前者是"钉死的持久化格式"，
                // 后者是随页面需要会变的接口形状，理由见 ChannelSnapshot 的类注释。
                writeSnapshot(type, name, bundle.channel().getVersion(),
                        ChannelSnapshot.of(bundle), changeNote, operator, now);
            }
            case MODEL -> {
                ModelEntity row = requireRow(modelMapper.selectById(name), type, name);
                row.markPublished(now, operator);
                modelMapper.updateById(row);
                // 快照里含<b>明文 apiKey</b>：回滚必须能恢复旧密钥，所以这里不能打码。
                // 与主表存明文是同一处已知债（见 ModelEntity 的类注释），不是这一处的疏漏。
                writeSnapshot(type, name, row.getVersion(), row, changeNote, operator, now);
            }
            case WORKFLOW -> {
                WorkflowEntity row = requireRow(workflowMapper.selectById(name), type, name);
                // 发布是唯一的强制校验点：引擎按发布版本执行，放一棵有环、或引用了不存在 agent
                // 的图上线，代价是"运行时才炸"，而那时前面的节点已经产生副作用了。
                // 注意校验在 markPublished <b>之前</b>：先改状态再校验的话，校验失败时
                // 主表已经写着已发布，而这个版本永远不会有一份快照。
                workflows.validateForPublish(row);
                row.markPublished(now, operator);
                workflowMapper.updateById(row);
                writeSnapshot(type, name, row.getVersion(), row, changeNote, operator, now);
                workflows.projectNodeRefs(row);
            }
        }
    }

    @Override
    @Transactional
    public void rollback(ResourceType type, String name, int version, String operator) {
        ResourceVersionEntity snapshot = findVersionRow(type, name, version);
        if (snapshot == null) {
            throw new ControlPlaneValidationException(type + " " + name + " 不存在版本 v" + version);
        }
        long now = System.currentTimeMillis();
        switch (type) {
            case PROMPT -> {
                PromptEntity old = readSnapshot(snapshot, PromptEntity.class);
                PromptEntity current = requireRow(promptMapper.selectById(name), type, name);
                // 主键以路径参数为准，不信快照里的键：快照是"当时的内容"，
                // 而"回滚到哪个资源"这件事是调用方刚刚决定的。
                old.setPromptKey(name);
                old.setDisplayName(pickDisplayName(old.getDisplayName(), current.getDisplayName(), name));
                old.advanceDraft(current, operator, now);
                promptMapper.deleteById(name);
                promptMapper.insert(old);
            }
            case MCP -> {
                McpServerEntity old = readSnapshot(snapshot, McpServerEntity.class);
                McpServerEntity current = requireRow(mcpMapper.selectById(name), type, name);
                old.setServerName(name);
                old.setDisplayName(pickDisplayName(old.getDisplayName(), current.getDisplayName(), name));
                old.advanceDraft(current, operator, now);
                mcpMapper.deleteById(name);
                mcpMapper.insert(old);
            }
            case SKILL -> {
                SkillSnapshot old = readSnapshot(snapshot, SkillSnapshot.class);
                SkillMetaEntity current = requireRow(skillMetaMapper.selectById(name), type, name);
                SkillMetaEntity meta = requireSnapshot(old.meta(), name, version);
                meta.setSkillName(name);
                meta.setDisplayName(pickDisplayName(meta.getDisplayName(), current.getDisplayName(), name));
                // 内容先回写：它不在本事务里（官方仓库自管事务），失败时 meta 还没被动过，
                // 因此最坏情况是"内容回了旧版、meta 还是新版"，页面上看得见，可再操作一次。
                writeSkillContent(name, meta.getDescription(), old.skillContent(), old.resources());
                meta.advanceDraft(current, operator, now);
                skillMetaMapper.deleteById(name);
                skillMetaMapper.insert(meta);
            }
            case AGENT -> {
                AgentDefinitionBundle old = readSnapshot(snapshot, AgentDefinitionBundle.class);
                AgentEntity current = requireRow(agentMapper.selectById(name), type, name);
                AgentEntity oldAgent = requireSnapshot(old == null ? null : old.getAgent(), name, version);
                oldAgent.setAgentName(name);
                oldAgent.setDisplayName(pickDisplayName(oldAgent.getDisplayName(), current.getDisplayName(), name));
                oldAgent.advanceDraft(current, operator, now);
                agents.replaceRows(old);
            }
            case CHANNEL -> {
                ChannelSnapshot old = readSnapshot(snapshot, ChannelSnapshot.class);
                ChannelEntity current = requireRow(channelMapper.selectById(name), type, name);
                ChannelDefinitionBundle bundle = requireSnapshot(old == null ? null : old.toBundle(), name, version);
                // 与 AGENT 分支同一条约定：主键以路径参数为准，不信快照里的键。
                bundle.channel().setChannelId(name);
                bundle.channel().setDisplayName(
                        pickDisplayName(bundle.channel().getDisplayName(), current.getDisplayName(), name));
                bundle.channel().advanceDraft(current, operator, now);
                channelMapper.deleteById(name);
                channelMapper.insert(bundle.channel());
                // 绑定也一起回滚：只还原渠道行、留下当前这批绑定，是回滚里最容易被忽略的错误 ——
                // 页面上看起来"回滚成功了"，实际生效的路由规则还是新的那套。
                channels.replaceBindings(name, bundle.bindings());
            }
            case MODEL -> {
                ModelEntity old = readSnapshot(snapshot, ModelEntity.class);
                ModelEntity current = requireRow(modelMapper.selectById(name), type, name);
                ModelEntity oldRow = requireSnapshot(old, name, version);
                // 主键以路径参数为准，不信快照里的键（同 AGENT / CHANNEL 分支的约定）
                oldRow.setModelKey(name);
                oldRow.setDisplayName(pickDisplayName(oldRow.getDisplayName(), current.getDisplayName(), name));
                // is_default 是<b>运维开关</b>而不是内容：回滚"端点改错了"这件事，
                // 不该顺手把"平台兜底模型是哪个"也改掉 —— 那会影响所有未声明 model_ref 的 agent，
                // 而用户以为自己只是退回了一个端点。
                oldRow.setIsDefault(current.getIsDefault());
                oldRow.advanceDraft(current, operator, now);
                modelMapper.deleteById(name);
                modelMapper.insert(oldRow);
            }
            case WORKFLOW -> {
                WorkflowEntity old = readSnapshot(snapshot, WorkflowEntity.class);
                WorkflowEntity current = requireRow(workflowMapper.selectById(name), type, name);
                WorkflowEntity oldRow = requireSnapshot(old, name, version);
                // 主键以路径参数为准，不信快照里的键（同其它分支的约定）
                oldRow.setWorkflowKey(name);
                oldRow.setDisplayName(pickDisplayName(oldRow.getDisplayName(), current.getDisplayName(), name));
                oldRow.advanceDraft(current, operator, now);
                workflowMapper.deleteById(name);
                workflowMapper.insert(oldRow);
                // 刻意<b>不动</b>引用投影：回滚只把旧内容写回草稿，线上仍是原来那一版
                //（advanceDraft 已保证 published_version 不变），所以已发布版本的引用没有变化。
                // 新版本的引用会在下一次"发布"时由 projectNodeRefs 投影出来。
            }
        }
        log.info("控制面回滚 {}: {} 到 v{}，内容成为新版本且状态置 DRAFT（需再发布一次才生效）operator={}",
                type, name, version, operator);
    }

    @Override
    public List<ResourceVersionInfo> listVersions(ResourceType type, String name) {
        // 刻意走 listVersionHeaders（只查 4 个投影列）：版本列表页不显示正文，
        // 而 agent 的快照是整束行 JSON，一次列表拖回几十上百 KB 纯属浪费。
        List<ResourceVersionEntity> rows = versionMapper.listVersionHeaders(type.name(), name);
        List<ResourceVersionInfo> versions = new ArrayList<>(rows.size());
        for (ResourceVersionEntity row : rows) {
            versions.add(new ResourceVersionInfo(
                    row.getVersion() == null ? 0 : row.getVersion(),
                    row.getChangeNote(),
                    row.getCreatedAtMs() == null ? 0L : row.getCreatedAtMs(),
                    row.getCreatedBy()));
        }
        return versions;
    }

    @Override
    public List<String> findReferencingAgents(ResourceType type, String name) {
        if (isBlank(name)) {
            return List.of();
        }
        // 四类资源的"引用落点"各不相同，这正是这里必须 switch 而不能统一处理的原因：
        // prompt 是单值外键列，skill / mcp 是 JSON 数组列，agent 则是子 agent 表里的被引用方。
        return switch (type) {
            case PROMPT -> refMapper.findAgentNamesByPromptKey(name);
            case SKILL -> refMapper.findAgentNamesBySkillName(name);
            case MCP -> refMapper.findAgentNamesByMcpName(name);
            case AGENT -> subAgentMapper.findAgentNamesBySubName(name);
            // 渠道不反向引用 agent（引用方向是"渠道绑 agent"），所以这里的答案是"没有"。
            // 反方向的删除保护由 findReferencingChannels 承担，别把两者搞混：
            // 本方法的返回值会被渲染成"被这些 agent 引用"，塞渠道名进去会误导用户。
            case CHANNEL -> List.of();
            // 模型是"被 agent 引用"的资源，反查落在四张表上（见 ModelMapper 的 UNION）。
            case MODEL -> modelMapper.findAgentNamesByModelKey(name);
            // 工作流的引用方向是"工作流的节点引用 agent"，agent 不认识工作流，
            // 所以"哪些 agent 引用了这个工作流"的答案是"没有"。
            // 反方向的删除保护（删 agent 时看它被哪些已发布的工作流引用）
            // 由 findReferencingWorkflows 承担，别把两者搞混 —— 本方法的返回值会被
            // 渲染成"被这些 agent 引用"，塞工作流名进去会误导用户。
            case WORKFLOW -> List.of();
        };
    }

    // ==================================================================================
    // 九、工作流定义（md_workflow）—— 第六类受治理资源
    // ==================================================================================

    /**
     * 全部工作流，最近改过的在前。
     *
     * <p>按 updated_at_ms 倒序而不是按名字：与 prompt / mcp 那几张表一致 ——
     * 这是一个"我最近动过什么"的治理视图；而模型那类是"挑一个用"的清单，才按名字排。
     */
    @Override
    public List<WorkflowEntity> listWorkflows() {
        return workflows.list();
    }

    @Override
    public WorkflowEntity findWorkflow(String workflowKey) {
        return workflows.find(workflowKey);
    }

    @Override
    public WorkflowEntity loadPublishedWorkflow(String workflowKey) {
        return workflows.loadPublished(workflowKey);
    }

    /**
     * 新建工作流草稿。
     *
     * <p>这里<b>不做完整校验</b>（不查环、不查引用是否存在），只做"能不能存进去"这一层。
     * 理由见 WorkflowValidator 的类注释第一节：页面上的图是一步步搭出来的，
     * 中途必然半成品；保存就拦截等于逼人先在心里把图画完。校验发生在发布与执行。
     */
    @Override
    @Transactional
    public boolean createWorkflow(WorkflowEntity workflow, String operator) {
        return workflows.create(workflow, operator);
    }

    /** 保存草稿：整体替换 + version+1 + 状态回 DRAFT；库里没有这个 key 时返回 false（控制器回 404）。 */
    @Override
    @Transactional
    public boolean saveWorkflow(WorkflowEntity workflow, String operator) {
        return workflows.save(workflow, operator);
    }

    /**
     * 删除工作流：定义 + 引用投影 + 版本快照。
     *
     * <p>引用投影必须一起删：留着的话，"删除 agent 之前的检查"会报出一个已经不存在的工作流名，
     * 而用户去页面上根本找不到它。
     */
    @Override
    @Transactional
    public void deleteWorkflow(String workflowKey) {
        workflows.delete(workflowKey);
    }

    @Override
    public List<String> findReferencingWorkflows(String agentName) {
        return workflows.findReferencing(agentName);
    }

    @Override
    public List<String> checkWorkflowSpec(WorkflowSpec spec) {
        return workflows.check(spec);
    }

    // ==================================================================================
    // 私有：快照读写
    // ==================================================================================

    /**
     * 落一份版本快照，并记录"这是一次发布"。
     *
     * <p>先删同版本旧行再插入，是为了让发布<b>幂等</b>：用户连点两次发布时 version 没变，
     * 第二次会撞 {@code uk_type_name_ver}，抛一个主键冲突给前端；
     * 而这两次的内容本来就完全相同，覆盖掉不丢任何信息。
     */
    private void writeSnapshot(ResourceType type, String name, Integer version, Object payload,
                               String changeNote, String operator, long now) {
        snapshots.write(type, name, version, payload, changeNote, operator, now);
    }

    /** 取指定版本快照的整行（含正文），回滚才需要。 */
    private ResourceVersionEntity findVersionRow(ResourceType type, String name, int version) {
        return snapshots.find(type, name, version);
    }

    private <T> T readSnapshot(ResourceVersionEntity snapshot, Class<T> payloadType) {
        return snapshots.read(snapshot, payloadType);
    }

    private static <T> T requireRow(T row, ResourceType type, String name) {
        if (row == null) {
            throw new ControlPlaneValidationException(type + " " + name + " 不存在");
        }
        return row;
    }

    private static <T> T requireSnapshot(T payload, String name, int version) {
        if (payload == null) {
            throw new ControlPlaneValidationException("版本快照内容损坏，无法回滚: " + name + " v" + version);
        }
        return payload;
    }
}
