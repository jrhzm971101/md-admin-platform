package com.md.agentplatform.controller.rag;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RagControllerSecurityContractTest {

    private static final String AGENT_USE =
            "@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')";

    @Test
    void streamingAndResourceEndpointsUseTheSamePlatformPermissionBoundary() throws Exception {
        assertAgentUse("answerStream");
        assertAgentUse("resource");
    }

    private static void assertAgentUse(String methodName) throws Exception {
        Method method = java.util.Arrays.stream(RagController.class.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals(methodName))
                .findFirst()
                .orElseThrow();
        PreAuthorize annotation = method.getAnnotation(PreAuthorize.class);
        assertEquals(AGENT_USE, annotation == null ? null : annotation.value());
    }
}
