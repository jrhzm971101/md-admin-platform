package com.md.agentplatform.server.tool.container.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ImageToolsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private ImageRegistryClient registry;
    private KubernetesImageClient kubernetes;
    private Toolkit toolkit;
    private UpdateComponentImage update;

    @BeforeEach
    void setUp() {
        registry = mock(ImageRegistryClient.class);
        kubernetes = mock(KubernetesImageClient.class);
        update = new UpdateComponentImage(registry, kubernetes);
        toolkit = new Toolkit();
        toolkit.registerTool(new GetImageProjects(registry));
        toolkit.registerTool(new GetImageRepositories(registry));
        toolkit.registerTool(new GetImageArtifacts(registry));
        toolkit.registerTool(update);
    }

    @Test
    void registersFourToolsAndMarksOnlyUpdateAsWrite() {
        assertTrue(toolkit.getToolNames().containsAll(Set.of(
                "get-image-projects", "get-image-repositories",
                "get-image-artifacts", "update-component-image")));
        assertTrue(toolkit.getTool("get-image-projects").isReadOnly());
        assertTrue(toolkit.getTool("get-image-artifacts").isReadOnly());
        assertFalse(toolkit.getTool("update-component-image").isReadOnly(),
                "写工具必须交给平台权限/审批策略");

        ToolSchema updateSchema = schemaOf("update-component-image");
        assertEquals(Set.of("environment", "component", "registryProject", "repository", "tag"),
                requiredOf(updateSchema));
        assertEquals(Set.of("environment"), requiredOf(schemaOf("get-image-projects")));
        assertEquals(Set.of("environment", "project"), requiredOf(schemaOf("get-image-repositories")));
        assertEquals(Set.of("environment", "project", "repository"),
                requiredOf(schemaOf("get-image-artifacts")));
    }

    @Test
    void updateValidatesArtifactBeforeCallingKubernetesAndReturnsEvidence() throws Exception {
        when(registry.requireArtifact("cameroon-uat", "mtn", "mindigital-risk-web", "135"))
                .thenReturn(new ImageRegistryClient.ImageArtifact(
                        "135", List.of("135"), "sha256:abc",
                        "harbor.example.com/mtn/mindigital-risk-web:135", "2026-12-17T01:02:03Z"));
        when(kubernetes.updateImageTag("cameroon-uat", ImageWorkload.DEPLOYMENT, "risk-web",
                null, "mindigital-risk-web", "135"))
                .thenReturn(new KubernetesImageClient.UpdateResult(
                        "cameroon-uat", "deployment", "cmr-uat", "risk-web", "risk-web",
                        "harbor.example.com/mtn/mindigital-risk-web:old-1",
                        "harbor.example.com/mtn/mindigital-risk-web:135", true, "rv-1"));

        JsonNode result = JSON.readTree(update.update(
                "cameroon-uat", null, "risk-web", "mtn", "mindigital-risk-web", "135", null, null));

        assertTrue(result.path("success").asBoolean());
        assertTrue(result.path("artifactValidated").asBoolean());
        assertTrue(result.path("changed").asBoolean());
        assertEquals("harbor.example.com/mtn/mindigital-risk-web:old-1",
                result.path("previousImage").asText());
        assertEquals("harbor.example.com/mtn/mindigital-risk-web:135", result.path("image").asText());
    }

    @Test
    void missingRegistryArtifactStopsBeforeKubernetesIsReadOrPatched() throws Exception {
        when(registry.requireArtifact("cameroon-uat", "mtn", "mindigital-risk-web", "bad"))
                .thenThrow(new ImageToolException("仓库 mtn/mindigital-risk-web 中不存在制品 tag=bad"));

        JsonNode result = JSON.readTree(update.update(
                "cameroon-uat", null, "risk-web", "mtn", "mindigital-risk-web", "bad", null, null));

        assertFalse(result.path("success").asBoolean());
        assertTrue(result.path("error").asText().contains("不存在制品"));
        verify(kubernetes, never()).updateImageTag(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    private ToolSchema schemaOf(String name) {
        return toolkit.getToolSchemas().stream()
                .filter(schema -> name.equals(schema.getName()))
                .findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parametersOf(ToolSchema schema) {
        return (Map<String, Object>) schema.getParameters();
    }

    @SuppressWarnings("unchecked")
    private static Set<String> requiredOf(ToolSchema schema) {
        Object required = parametersOf(schema).get("required");
        return required == null ? Set.of() : Set.copyOf((List<String>) required);
    }
}
