package com.md.agentplatform.server.config;

import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.MyBatisControlPlaneStore;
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
import com.md.agentplatform.server.workflow.WorkflowValidator;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.skill.repository.AgentSkillRepositoryInfo;
import io.agentscope.core.skill.repository.mysql.MysqlSkillRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

/**
 * 控制面元数据存储（{@code md_agent} / {@code md_prompt} / {@code md_mcp_server} / {@code md_skill_meta}）
 * 的装配。
 *
 * <h2>一、为什么手工 {@code @Bean} 而不在这些类上标 {@code @Component}</h2>
 * <ol>
 *   <li><b>skill 仓库必须由官方 Builder 造</b>：它不是自己能 new 出来的普通组件
 *       （{@code MysqlSkillRepository.builder(dataSource)…build()}），
 *       而"用哪个库、要不要自动建表、是否可写"这三个决定必须写在一个地方被人看见 ——
 *       散在某个类里做 static 初始化，出问题时没人知道它连的是哪个 schema；</li>
 *   <li><b>依赖集合要一眼可见</b>：Store 依赖 12 个 Mapper + 1 个 skill 仓库，
 *       全部摆在方法签名上，比一堆 {@code @Autowired} 字段更能说明它到底碰了哪些表；</li>
 *   <li><b>启动顺序</b>：两者必须在 {@code AgentManager} 初始化前就绪
 *       （装配期要按名字解析 prompt / skill / mcp 引用），显式的 Bean 方法把这条依赖写进了容器图。</li>
 * </ol>
 *
 * <h2>二、这里为什么没有开关（与 {@code TraceStoreConfig} 不同）</h2>
 * 链路归档关掉是有意义的（纯内存也能跑）。控制面存储关不掉：
 * 它是元数据的<b>唯一</b>来源，没有它一个 agent 都装配不出来。
 * 与其给一个"关掉就起不来"的开关，不如让它在启动阶段就大声失败。
 *
 * <h2>三、skill 内容为什么会写到另一个 schema</h2>
 * 官方 {@link AgentSkillRepository} 对库名做标识符白名单校验（只允许字母数字下划线），
 * 而本项目业务库名 {@code md-agent-platform} 带连字符，会被它直接拒绝（设计文档 §4.3.1）。
 * 所以 skill 内容落在独立库（默认 {@code agentscope}），库名由
 * {@code agent-platform.control-plane-skill-database} 配置。
 */
@Configuration
public class ControlPlaneStoreConfig {

    private static final Logger log = LoggerFactory.getLogger(ControlPlaneStoreConfig.class);

    /**
     * 官方 skill 内容仓库（内容表在<b>另一个 schema</b>）。
     *
     * <p>{@code createIfNotExist(true)}：首次构造时它自己 CREATE DATABASE + CREATE TABLE，
     * 所以新环境不需要额外执行 DDL；已存在的库/表则原样使用。
     *
     * <p>{@code writeable(true)}：控制面要能新建/覆盖 skill。官方实现在只读时
     * {@code save()} 会直接返回 false 并打一条 warn，那种"保存没反应"的问题很难查，
     * 这里明确写成可写。
     *
     * <p>容器关停时会调用它的 {@code close()}（{@code AutoCloseable} 由 Spring 自动推断销毁方法）。
     */
    @Bean
    public AgentSkillRepository controlPlaneSkillRepository(DataSource dataSource,
                                                            AgentPlatformProperties properties) {
        String database = properties.getControlPlaneSkillDatabase();
        AgentSkillRepository repository = MysqlSkillRepository.builder(dataSource)
                .databaseName(database)
                .createIfNotExist(true)
                .writeable(true)
                .build();
        // 启动日志必须带上库名：这是排查"skill 保存了但查不到"的第一现场
        // （最常见的原因是库名被配成业务库，要么被官方校验拒绝，要么写到了别处）。
        // location 由框架拼成 "库名/内容表名"，正好够定位；不要只打一句"仓库已就绪"。
        AgentSkillRepositoryInfo info = repository.getRepositoryInfo();
        log.info("控制面 skill 内容仓库已就绪：type={} location={} 可写={}", info.getType(),
                info.getLocation(), info.isWritable());
        return repository;
    }

    /** 控制面元数据存储：13 个 Mapper + 官方 skill 仓库。写路径的事务边界在实现类里（标在方法上）。 */
    @Bean("controlPlaneStore")
    public ControlPlaneStore controlPlaneStore(AgentMapper agentMapper, AgentRefMapper refMapper,
                                               AgentRuntimeMapper runtimeMapper,
                                               AgentMemoryMapper memoryMapper,
                                               AgentWorkspaceMapper workspaceMapper,
                                               AgentSubAgentMapper subAgentMapper,
                                               AgentToolGroupMapper agentToolGroupMapper,
                                               ToolGroupMapper toolGroupMapper,
                                               PromptMapper promptMapper, McpServerMapper mcpMapper,
                                               ModelMapper modelMapper,
                                               SkillMetaMapper skillMetaMapper,
                                               ResourceVersionMapper versionMapper,
                                               ChannelMapper channelMapper,
                                               ChannelBindingMapper channelBindingMapper,
                                               WorkflowMapper workflowMapper,
                                               WorkflowNodeRefMapper workflowNodeRefMapper,
                                               WorkflowValidator workflowValidator,
                                               AgentSkillRepository controlPlaneSkillRepository) {
        return new MyBatisControlPlaneStore(agentMapper, refMapper, runtimeMapper, memoryMapper,
                workspaceMapper, subAgentMapper, agentToolGroupMapper, toolGroupMapper,
                promptMapper, mcpMapper, modelMapper, skillMetaMapper,
                versionMapper,
                controlPlaneSkillRepository, channelMapper, channelBindingMapper,
                workflowMapper, workflowNodeRefMapper, workflowValidator);
    }
}
