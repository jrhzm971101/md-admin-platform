package com.md.agentplatform.security;

import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ResourceAccessAuthorizerTest {

    @Test
    void resourceExpressionDelegatesToDataRoleService() {
        DataRoleAccessService authorization = mock(DataRoleAccessService.class);
        ResourceAccessAuthorizer authorizer = new ResourceAccessAuthorizer(authorization);
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("7")
                .claim("role", "VIEWER")
                .build();

        assertTrue(authorizer.requireResource(
                new JwtAuthenticationToken(jwt), "AGENT", "demo-agent"));

        verify(authorization).requireResourceAccess(
                jwt, DataRoleResourceType.AGENT, "demo-agent");
    }

    @Test
    void agentInvocationExpressionDelegatesToRecursiveCheck() {
        DataRoleAccessService authorization = mock(DataRoleAccessService.class);
        ResourceAccessAuthorizer authorizer = new ResourceAccessAuthorizer(authorization);
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("8")
                .claim("role", "VIEWER")
                .build();

        assertTrue(authorizer.requireAgentInvocation(
                new JwtAuthenticationToken(jwt), "k8s_agent"));

        verify(authorization).requireAgentInvocation(jwt, "k8s_agent");
    }
}
