package com.md.agentplatform.server.tool.artifact;

import com.md.agentplatform.server.artifact.ArtifactService;
import com.md.agentplatform.server.config.ArtifactProperties;
import com.md.agentplatform.server.config.SandboxProperties;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class ArtifactExportToolTest {

    @Test
    void registersThreeExportToolsWithoutLeakingTrustedContextToTheModel() {
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new ArtifactExportTool(
                mock(ArtifactService.class), new SandboxProperties(), new ArtifactProperties()));

        assertNotNull(toolkit.getTool("artifact-export-text"));
        assertNotNull(toolkit.getTool("artifact-export-json"));
        assertNotNull(toolkit.getTool("artifact-export-csv"));
        assertNotNull(toolkit.getTool("artifact-upload-file"));
        assertFalse(toolkit.getTool("artifact-export-csv")
                .getParameters().toString().contains("ArtifactToolContext"));
        assertFalse(toolkit.getTool("artifact-upload-file")
                .getParameters().toString().contains("RuntimeContext"));
    }

    @Test
    void csvUsesRfcEscapingAndNeutralizesSpreadsheetFormulas() {
        String csv = ArtifactExportTool.csv(
                List.of("名称", "说明"),
                List.of(
                        List.of("=SUM(A1:A2)", "a,b"),
                        List.of("正常", "含有\"引号\"")));

        assertTrue(csv.startsWith("名称,说明\r\n"));
        assertTrue(csv.contains("'=SUM(A1:A2),\"a,b\"\r\n"));
        assertTrue(csv.contains("正常,\"含有\"\"引号\"\"\"\r\n"));
        assertEquals(3, csv.split("\r\n").length);
    }
}
