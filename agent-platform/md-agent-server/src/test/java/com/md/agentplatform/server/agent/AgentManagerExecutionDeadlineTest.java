package com.md.agentplatform.server.agent;

import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.runtime.AgentExecutionTimeoutException;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class AgentManagerExecutionDeadlineTest {

    @Test
    void 主执行完成后立即结束不等待总时长定时器() {
        AgentManager manager = managerWithTimeout(Duration.ofSeconds(5));
        Agent agent = mock(Agent.class);
        Flux<AgentEvent> source = Flux.just(new TextBlockDeltaEvent("r", "a", "ok"));

        long started = System.currentTimeMillis();
        @SuppressWarnings("unchecked")
        Flux<AgentEvent> bounded = ReflectionTestUtils.invokeMethod(
                manager, "withExecutionDeadline", agent, RuntimeContext.empty(), source);
        assertEquals(1, bounded.collectList().block(Duration.ofSeconds(1)).size());
        long elapsed = System.currentTimeMillis() - started;
        org.junit.jupiter.api.Assertions.assertTrue(elapsed < 1000,
                "主执行完成后不应继续等待 5 秒定时器，实际耗时 " + elapsed + "ms");
    }

    @Test
    void 执行超时返回明确超时异常() {
        AgentManager manager = managerWithTimeout(Duration.ofMillis(30));
        @SuppressWarnings("unchecked")
        Flux<AgentEvent> bounded = ReflectionTestUtils.invokeMethod(
                manager, "withExecutionDeadline",
                mock(Agent.class), RuntimeContext.empty(), Flux.<AgentEvent>never());

        RuntimeException error = assertThrows(RuntimeException.class,
                () -> bounded.collectList().block(Duration.ofSeconds(1)));
        assertInstanceOf(AgentExecutionTimeoutException.class, error);
    }

    @Test
    void 零时长显式关闭主执行总时长限制() {
        AgentManager manager = managerWithTimeout(Duration.ZERO);
        Flux<AgentEvent> source = Flux.<AgentEvent>just(new TextBlockDeltaEvent("r", "a", "ok"))
                .delayElements(Duration.ofMillis(50));

        @SuppressWarnings("unchecked")
        Flux<AgentEvent> bounded = ReflectionTestUtils.invokeMethod(
                manager, "withExecutionDeadline",
                mock(Agent.class), RuntimeContext.empty(), source);

        assertEquals(1, bounded.collectList().block(Duration.ofSeconds(1)).size());
    }

    private static AgentManager managerWithTimeout(Duration timeout) {
        AgentManager manager = new AgentManager();
        PlatformRuntimeProperties properties = new PlatformRuntimeProperties();
        properties.getAgent().setMaxExecutionTime(timeout);
        ReflectionTestUtils.setField(manager, "runtimeProperties", properties);
        return manager;
    }
}
