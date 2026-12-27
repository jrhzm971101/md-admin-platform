package com.md.agentplatform.config;

import com.md.agentplatform.server.analytics.AnalyticsTelemetryService;
import com.md.agentplatform.server.analytics.entity.AuditLogEntity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class AuditWebFilterTest {

    @Test
    void recordsMutatingControlPlaneRequest() {
        AnalyticsTelemetryService telemetry = mock(AnalyticsTelemetryService.class);
        AuditWebFilter filter = new AuditWebFilter(telemetry);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/models/model-a/publish")
                        .header("X-Operator", "admin")
                        .header("X-Request-ID", "req-test-12345678")
                        .build());
        WebFilterChain chain = current -> {
            current.getResponse().setStatusCode(HttpStatus.OK);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        ArgumentCaptor<AuditLogEntity> captor = ArgumentCaptor.forClass(AuditLogEntity.class);
        verify(telemetry).recordAudit(captor.capture());
        AuditLogEntity event = captor.getValue();
        assertThat(event.getActor()).isEqualTo("admin");
        assertThat(event.getResourceType()).isEqualTo("MODEL");
        assertThat(event.getResourceKey()).isEqualTo("model-a");
        assertThat(event.getAction()).isEqualTo("PUBLISH");
        assertThat(event.getStatus()).isEqualTo("SUCCESS");
        assertThat(event.getHttpStatus()).isEqualTo(200);
        assertThat(event.getRequestId()).isEqualTo("req-test-12345678");
    }

    @Test
    void ignoresChatRequestsBecauseUsageFactsCoverThem() {
        AnalyticsTelemetryService telemetry = mock(AnalyticsTelemetryService.class);
        AuditWebFilter filter = new AuditWebFilter(telemetry);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/agents/a/chat").build());

        filter.filter(exchange, current -> Mono.empty()).block();

        verify(telemetry, never()).recordAudit(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void stripsWebFluxBasePathBeforeClassifyingControlPlaneRequest() {
        AnalyticsTelemetryService telemetry = mock(AnalyticsTelemetryService.class);
        AuditWebFilter filter = new AuditWebFilter(telemetry);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.put("/agent-platform/api/data-roles/k8s_operator")
                        .header("X-Operator", "admin")
                        .build());

        filter.filter(exchange, current -> {
            current.getResponse().setStatusCode(HttpStatus.OK);
            return Mono.empty();
        }).block();

        ArgumentCaptor<AuditLogEntity> captor = ArgumentCaptor.forClass(AuditLogEntity.class);
        verify(telemetry).recordAudit(captor.capture());
        AuditLogEntity event = captor.getValue();
        assertThat(event.getPath()).isEqualTo("/api/data-roles/k8s_operator");
        assertThat(event.getResourceType()).isEqualTo("DATA_ROLE");
        assertThat(event.getResourceKey()).isEqualTo("k8s_operator");
        assertThat(event.getAction()).isEqualTo("UPDATE");
    }

    @Test
    void recordsSessionDeleteAndArchiveTargets() {
        AnalyticsTelemetryService telemetry = mock(AnalyticsTelemetryService.class);
        AuditWebFilter filter = new AuditWebFilter(telemetry);
        MockServerWebExchange delete = MockServerWebExchange.from(
                MockServerHttpRequest.delete(
                                "/agent-platform/api/sessions?userId=admin&sessionId=console-1")
                        .build());

        filter.filter(delete, current -> {
            current.getResponse().setStatusCode(HttpStatus.OK);
            return Mono.empty();
        }).block();

        ArgumentCaptor<AuditLogEntity> captor = ArgumentCaptor.forClass(AuditLogEntity.class);
        verify(telemetry).recordAudit(captor.capture());
        assertThat(captor.getValue().getResourceType()).isEqualTo("SESSION");
        assertThat(captor.getValue().getResourceKey()).isEqualTo("console-1");
        assertThat(captor.getValue().getAction()).isEqualTo("DELETE");
    }
}
