package com.md.agentplatform.server.rag;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ElasticsearchReadRetryTest {

    @Test
    void retriesOnceAndReturnsSuccessfulResult() throws Exception {
        AtomicInteger calls = new AtomicInteger();

        String result = ElasticsearchReadRetry.execute("test", () -> {
            if (calls.incrementAndGet() == 1) {
                throw new IOException("Connection reset");
            }
            return "ok";
        });

        assertThat(result).isEqualTo("ok");
        assertThat(calls).hasValue(2);
    }

    @Test
    void stopsAfterTwoAttempts() {
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> ElasticsearchReadRetry.execute("test", () -> {
            calls.incrementAndGet();
            throw new IOException("Connection reset");
        }))
                .isInstanceOf(IOException.class)
                .hasMessage("Connection reset");
        assertThat(calls).hasValue(2);
    }
}
