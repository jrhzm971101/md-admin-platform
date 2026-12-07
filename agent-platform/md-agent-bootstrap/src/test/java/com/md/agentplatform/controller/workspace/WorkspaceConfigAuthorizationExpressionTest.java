package com.md.agentplatform.controller.workspace;

import com.md.agentplatform.model.workspace.request.WorkspaceConfigRequests;
import org.junit.jupiter.api.Test;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;

import static org.assertj.core.api.Assertions.assertThat;

/** 防止 @PreAuthorize 中的 #request.agentName 在 JDK record 上解析失效。 */
class WorkspaceConfigAuthorizationExpressionTest {

    private final SpelExpressionParser parser = new SpelExpressionParser();

    @Test
    void requestRecordPropertiesResolveInAuthorizationExpression() {
        WorkspaceConfigRequests.SaveRequest request =
                new WorkspaceConfigRequests.SaveRequest(
                        "writer", "AGENT", "writer", "AGENTS.md", "# Agent", 1L, null);
        EvaluationContext context = new StandardEvaluationContext();
        context.setVariable("request", request);

        Object agentName = parser.parseExpression("#request.agentName").getValue(context);

        assertThat(agentName).isEqualTo("writer");
    }
}
