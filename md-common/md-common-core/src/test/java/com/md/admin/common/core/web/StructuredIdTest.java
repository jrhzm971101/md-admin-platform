package com.md.admin.common.core.web;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructuredIdTest {

    @Test
    void createsRecognizableAndParseableIds() {
        Instant instant = Instant.parse("2026-12-07T10:45:12.123Z");

        String id = StructuredId.create(
                "req", instant, "edge", "agent", "get", 16);

        assertTrue(id.startsWith("req-20261207t"));
        assertTrue(id.contains("-edge-agent-get-"));
        assertEquals(instant, StructuredId.parseTimestamp(id));
    }

    @Test
    void parsesLegacyIdsAsHavingNoTimestamp() {
        assertNull(StructuredId.parseTimestamp("2f6b0b44-6b9d-4f20-a5ef-b8e9fd3412d1"));
    }
}
