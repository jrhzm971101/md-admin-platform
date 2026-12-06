package com.md.admin.common.core.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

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
        assertEquals(36, injected.length());
        assertEquals(36, shortValue.length());
    }
}
