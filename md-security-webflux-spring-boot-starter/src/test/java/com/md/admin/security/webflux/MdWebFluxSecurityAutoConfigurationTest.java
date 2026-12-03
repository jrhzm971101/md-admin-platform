package com.md.admin.security.webflux;

import com.md.admin.security.webflux.config.MdWebFluxSecurityAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.web.server.SecurityWebFilterChain;

import static org.assertj.core.api.Assertions.assertThat;

class MdWebFluxSecurityAutoConfigurationTest {

    private final ReactiveWebApplicationContextRunner contextRunner =
            new ReactiveWebApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(
                            MdWebFluxSecurityAutoConfiguration.class));

    @Test
    void disabledModeCreatesPermitAllChainWithoutJwtDecoder() {
        contextRunner
                .withPropertyValues("md.security.enabled=false")
                .run(context -> assertThat(context)
                        .hasSingleBean(SecurityWebFilterChain.class)
                        .doesNotHaveBean(ReactiveJwtDecoder.class));
    }

    @Test
    void enabledModeCreatesJwtResourceServerChain() {
        contextRunner
                .withPropertyValues(
                        "md.security.enabled=true",
                        "md.security.platform-code=agent")
                .run(context -> assertThat(context)
                        .hasSingleBean(SecurityWebFilterChain.class)
                        .hasSingleBean(ReactiveJwtDecoder.class));
    }
}
