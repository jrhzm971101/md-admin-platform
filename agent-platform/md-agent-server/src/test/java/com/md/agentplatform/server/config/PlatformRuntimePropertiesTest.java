package com.md.agentplatform.server.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformRuntimePropertiesTest {

    @Test
    void defaultsAreValid() {
        assertDoesNotThrow(() -> new PlatformRuntimeProperties().validate());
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
