package com.md.agentplatform.server.controlplane;

import com.md.agentplatform.server.agent.middleware.AgentRunTraceMiddleware;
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
        AgentRunTraceMiddleware trace = mock(AgentRunTraceMiddleware.class);
        when(context.getBeanDefinitionNames()).thenReturn(new String[]{"customMiddleware", "trace"});
        when(context.getBean("customMiddleware")).thenReturn(custom);
        when(context.getBean("trace")).thenReturn(trace);

        MiddlewareCatalog catalog = new MiddlewareCatalog();
        ReflectionTestUtils.setField(catalog, "applicationContext", context);

        assertThat(catalog.list())
                .extracting(MiddlewareCatalog.MiddlewareMeta::beanName)
                .containsExactly("customMiddleware");
    }
}
