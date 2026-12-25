package com.md.agentplatform.server.controlplane;

import com.md.agentplatform.server.agent.middleware.AgentActingTraceMiddleware;
import com.md.agentplatform.server.agent.middleware.AgentControlEventTraceMiddleware;
import com.md.agentplatform.server.agent.middleware.AgentLifecycleTraceMiddleware;
import com.md.agentplatform.server.agent.middleware.AgentReasoningTraceMiddleware;
import io.agentscope.core.middleware.MiddlewareBase;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MiddlewareCatalogTest {

    @Test
    void systemTraceMiddlewareIsNotReturnedAsUserConfigurable() {
        ApplicationContext context = mock(ApplicationContext.class);
        MiddlewareBase custom = mock(MiddlewareBase.class);
        AgentLifecycleTraceMiddleware lifecycle = mock(AgentLifecycleTraceMiddleware.class);
        AgentReasoningTraceMiddleware reasoning = mock(AgentReasoningTraceMiddleware.class);
        AgentActingTraceMiddleware acting = mock(AgentActingTraceMiddleware.class);
        AgentControlEventTraceMiddleware control = mock(AgentControlEventTraceMiddleware.class);
        when(context.getBeanDefinitionNames()).thenReturn(new String[]{
                "customMiddleware", "lifecycle", "reasoning", "acting", "control"});
        when(context.getBean("customMiddleware")).thenReturn(custom);
        when(context.getBean("lifecycle")).thenReturn(lifecycle);
        when(context.getBean("reasoning")).thenReturn(reasoning);
        when(context.getBean("acting")).thenReturn(acting);
        when(context.getBean("control")).thenReturn(control);

        MiddlewareCatalog catalog = new MiddlewareCatalog();
        ReflectionTestUtils.setField(catalog, "applicationContext", context);

        assertThat(catalog.list())
                .extracting(MiddlewareCatalog.MiddlewareMeta::beanName)
                .containsExactly("customMiddleware");
    }
}
