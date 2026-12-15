package com.md.agentplatform.controller.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentArtifactControllerTest {

    @Test
    void contentDispositionKeepsChineseNameAndCannotInjectHeader() {
        String header = AgentArtifactController.contentDisposition("报告\r\nX-Evil: 1.csv");

        assertTrue(header.contains("filename*=UTF-8''"));
        assertTrue(header.contains("%E6%8A%A5%E5%91%8A"));
        assertFalse(header.contains("\r"));
        assertFalse(header.contains("\n"));
    }
}
