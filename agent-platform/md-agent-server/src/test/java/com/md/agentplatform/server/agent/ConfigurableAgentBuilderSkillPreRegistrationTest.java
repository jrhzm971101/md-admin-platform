package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 动态 Skill 的运行时加载工具必须在装配期就存在。
 *
 * <p>框架 2.1.0-beta2 的运行时首注册存在 check-then-register 并发竞态：同一个子 Agent 被
 * 并行派发时，第二个执行可能撞上 “already registered”。提前注册后运行时检查直接短路。
 */
class ConfigurableAgentBuilderSkillPreRegistrationTest {

    private static final String LOAD_TOOL = "load_skill_through_path";

    @Test
    void 动态技能开启时在装配期注册且重复调用保持幂等() {
        Agent agent = mock(Agent.class);
        Toolkit toolkit = new Toolkit();
        when(agent.getToolkit()).thenReturn(toolkit);
        AgentDefinition definition = new AgentDefinition();
        definition.setName("skill-pre-register");
        definition.setDynamicSkillsEnabled(true);

        ConfigurableAgentBuilder builder = new ConfigurableAgentBuilder();
        ReflectionTestUtils.invokeMethod(
                builder,
                "preRegisterRuntimeSkillTool",
                agent,
                definition,
                mock(AgentSkillRepository.class));

        assertNotNull(toolkit.getTool(LOAD_TOOL));
        Object registered = toolkit.getTool(LOAD_TOOL);

        // 重复预注册不能抛异常，也不能替换已有工具实例。
        ReflectionTestUtils.invokeMethod(
                builder,
                "preRegisterRuntimeSkillTool",
                agent,
                definition,
                mock(AgentSkillRepository.class));
        assertNotNull(toolkit.getTool(LOAD_TOOL));
        org.junit.jupiter.api.Assertions.assertSame(registered, toolkit.getTool(LOAD_TOOL));
    }

    @Test
    void 动态技能显式关闭时不注入加载工具() {
        Agent agent = mock(Agent.class);
        Toolkit toolkit = new Toolkit();
        when(agent.getToolkit()).thenReturn(toolkit);
        AgentDefinition definition = new AgentDefinition();
        definition.setName("skill-pre-register-disabled");
        definition.setDynamicSkillsEnabled(false);

        ReflectionTestUtils.invokeMethod(
                new ConfigurableAgentBuilder(),
                "preRegisterRuntimeSkillTool",
                agent,
                definition,
                mock(AgentSkillRepository.class));

        assertFalse(toolkit.getToolNames().contains(LOAD_TOOL));
    }
}
