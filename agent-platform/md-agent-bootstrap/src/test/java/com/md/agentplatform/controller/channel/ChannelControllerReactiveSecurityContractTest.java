package com.md.agentplatform.controller.channel;

import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import org.springframework.security.access.prepost.PreAuthorize;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChannelControllerReactiveSecurityContractTest {

    @Test
    void everyPreAuthorizedEndpointReturnsAReactivePublisher() {
        List<String> invalid = Arrays.stream(ChannelController.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(PreAuthorize.class))
                .filter(method -> !Publisher.class.isAssignableFrom(method.getReturnType()))
                .map(method -> method.getName() + " -> " + method.getReturnType().getSimpleName())
                .toList();

        assertThat(invalid)
                .as("@PreAuthorize methods in WebFlux controllers must return Mono or Flux")
                .isEmpty();
    }
}
