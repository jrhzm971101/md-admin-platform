package com.md.admin.common.core.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestIdentityTest {

    @Test
    void acceptsSafeValuesAndNormalizesCase() {
        assertEquals("req-12345678", RequestIdentity.resolve(" REQ-12345678 "));
    }

    @Test
    void rejectsHeaderInjectionAndShortValues() {
        String injected = RequestIdentity.resolve("bad\r\nx-log: forged");
        String shortValue = RequestIdentity.resolve("short");

        assertNotEquals("bad\r\nx-log: forged", injected);
        assertNotEquals("short", shortValue);
        assertTrue(injected.startsWith("req-"));
        assertTrue(shortValue.startsWith("req-"));
        assertNotNull(StructuredId.parseTimestamp(injected));
        assertNotNull(StructuredId.parseTimestamp(shortValue));
    }

    @Test
    void generatesRequestAndTraceIdsWithDistinguishableKinds() {
        String requestId = RequestIdentity.newValue();
        String traceId = RequestIdentity.newTraceValue();

        assertTrue(requestId.startsWith("req-"));
        assertTrue(traceId.startsWith("trc-"));
        assertNotNull(StructuredId.parseTimestamp(requestId));
        assertNotNull(StructuredId.parseTimestamp(traceId));
    }

    @Test
    void acceptsNginxStructuredIdsWithTimezoneOffset() {
        String value = "req-20261207t184512123+0800-edge-agent-get-"
                + "01af4f68ac4f4aa9";

        assertEquals(value, RequestIdentity.resolve(value));
    }
}
