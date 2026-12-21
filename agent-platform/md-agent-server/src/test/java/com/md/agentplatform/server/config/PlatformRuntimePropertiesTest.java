package com.md.agentplatform.server.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformRuntimePropertiesTest {

    @Test
    void defaultsAreValid() {
        assertDoesNotThrow(() -> new PlatformRuntimeProperties().validate());
    }

    @Test
    void defaultMaxExecutionTimeIsOneHour() {
        assertEquals(Duration.ofHours(1),
                new PlatformRuntimeProperties().getAgent().getMaxExecutionTime());
    }

    @Test
    void zeroMaxExecutionTimeDisablesDeadline() {
        PlatformRuntimeProperties properties = new PlatformRuntimeProperties();
        properties.getAgent().setMaxExecutionTime(Duration.ZERO);

        assertDoesNotThrow(properties::validate);
    }

    @Test
    void bindsZeroDurationAsDisabledDeadline() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("agent-platform.runtime.agent.max-execution-time", "0s");

        PlatformRuntimeProperties properties = Binder.get(environment)
                .bind("agent-platform.runtime", PlatformRuntimeProperties.class)
                .get();

        assertTrue(properties.getAgent().getMaxExecutionTime().isZero());
        assertDoesNotThrow(properties::validate);
    }

    @Test
    void rejectsNegativeMaxExecutionTime() {
        PlatformRuntimeProperties properties = new PlatformRuntimeProperties();
        properties.getAgent().setMaxExecutionTime(Duration.ofSeconds(-1));

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class, properties::validate);

        assertTrue(error.getMessage().contains("agent.max-execution-time"));
    }

    @Test
    void rejectsInvalidThreadPoolRelationship() {
        PlatformRuntimeProperties properties = new PlatformRuntimeProperties();
        properties.getAsync().setCorePoolSize(40);
        properties.getAsync().setMaxPoolSize(8);

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class, properties::validate);

        assertTrue(error.getMessage().contains("core-pool-size"));
    }

    @Test
    void rejectsNonPositiveTimeout() {
        PlatformRuntimeProperties properties = new PlatformRuntimeProperties();
        properties.getMcp().setDatabaseDefaultTimeout(Duration.ZERO);

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class, properties::validate);

        assertTrue(error.getMessage().contains("database-default-timeout"));
    }
}
