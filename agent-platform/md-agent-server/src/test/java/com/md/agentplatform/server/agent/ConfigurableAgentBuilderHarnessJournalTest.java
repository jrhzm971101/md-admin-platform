package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.server.config.AgentPlatformProperties;
import com.md.agentplatform.server.config.SandboxProperties;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.extensions.mysql.state.MysqlAgentStateStore;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;

class ConfigurableAgentBuilderHarnessJournalTest {

    @Test
    void disablesNativeJournalForHarnessWhenSandboxStateStoreIsConfigured() {
        ConfigurableAgentBuilder platformBuilder = new ConfigurableAgentBuilder();
        SandboxProperties sandbox = new SandboxProperties();
        sandbox.setEnabled(true);
        AgentPlatformProperties platform = mock(AgentPlatformProperties.class);
        when(platform.getStateStoreDatabase()).thenReturn("md_agent_state");
        ReflectionTestUtils.setField(platformBuilder, "sandboxProperties", sandbox);
        ReflectionTestUtils.setField(platformBuilder, "platformProperties", platform);
        ReflectionTestUtils.setField(platformBuilder, "dataSource", mock(DataSource.class));

        HarnessAgent.Builder harness = HarnessAgent.builder();
        AgentDefinition definition = new AgentDefinition();
        definition.setName("monitoring_agent");

        try (MockedConstruction<MysqlAgentStateStore> ignored =
                     mockConstruction(MysqlAgentStateStore.class)) {
            ReflectionTestUtils.invokeMethod(
                    platformBuilder, "applyStateStore", harness, definition);
        }

        assertFalse((Boolean) ReflectionTestUtils.getField(harness, "journalEnabled"));
    }
}
