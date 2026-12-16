package com.md.agentplatform.server.sandbox;

import com.md.agentplatform.server.config.SandboxProperties;
import io.agentscope.extensions.sandbox.kubernetes.client.crd.SandboxClaim;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.client.KubernetesClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 清理超过空闲时间的 SESSION 沙箱。
 *
 * <p>启用 session 复用后，沙箱不再在每轮结束时删除。每个 claim 在创建/恢复和活跃执行期间
 * 会刷新 {@link SessionReusableKubernetesSandboxClient#LAST_USED_ANNOTATION}；
 * 本任务只清理超过 {@code agent-platform.sandbox.idle-timeout} 没有使用的 claim。
 */
public class SandboxIdleCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(SandboxIdleCleanupJob.class);

    /** 只清理 AgentScope Java 客户端创建的 claim，避免误删同 namespace 下其他系统资源。 */
    private static final String AGENTSCOPE_CREATED_BY_SELECTOR =
            "agents.x-k8s.io/created-by=agentscope-java-client";

    private final KubernetesClient kubernetesClient;
    private final SandboxProperties properties;

    public SandboxIdleCleanupJob(KubernetesClient kubernetesClient, SandboxProperties properties) {
        this.kubernetesClient = kubernetesClient;
        this.properties = properties;
    }

    @Scheduled(
            fixedDelayString = "${agent-platform.sandbox.idle-cleanup-interval-ms:60000}",
            initialDelayString = "${agent-platform.sandbox.idle-cleanup-interval-ms:60000}")
    public void cleanupIdleSandboxes() {
        if (!properties.isSessionReuse()) {
            return;
        }
        Duration idleTimeout = properties.getIdleTimeout();
        if (idleTimeout == null || idleTimeout.isZero() || idleTimeout.isNegative()) {
            return;
        }
        long now = System.currentTimeMillis();
        long cutoff = now - idleTimeout.toMillis();
        String namespace = properties.getNamespace();
        if (namespace == null || namespace.isBlank()) {
            return;
        }
        try {
            List<SandboxClaim> claims = kubernetesClient.resources(SandboxClaim.class)
                    .inNamespace(namespace)
                    .withLabelSelector(AGENTSCOPE_CREATED_BY_SELECTOR)
                    .list()
                    .getItems();
            for (SandboxClaim claim : claims) {
                if (claim.getMetadata() == null || claim.getMetadata().getName() == null) {
                    continue;
                }
                if (claim.getMetadata().getDeletionTimestamp() != null) {
                    continue;
                }
                Long lastUsedAt = lastUsedAtMs(claim.getMetadata());
                if (lastUsedAt == null || lastUsedAt > cutoff) {
                    continue;
                }
                String name = claim.getMetadata().getName();
                try {
                    kubernetesClient.resources(SandboxClaim.class)
                            .inNamespace(namespace)
                            .withName(name)
                            .delete();
                    log.info("[sandbox-cleanup] 删除空闲 SESSION 沙箱 claim={}/{}，空闲 {}s",
                            namespace, name, Math.max(0, (now - lastUsedAt) / 1000));
                } catch (Exception e) {
                    log.warn("[sandbox-cleanup] 删除空闲 claim 失败 claim={}/{}: {}",
                            namespace, name, e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("[sandbox-cleanup] 列出 SESSION 沙箱失败 namespace={}: {}",
                    namespace, e.getMessage());
        }
    }

    static Long lastUsedAtMs(ObjectMeta metadata) {
        if (metadata == null) {
            return null;
        }
        Map<String, String> annotations = metadata.getAnnotations();
        if (annotations != null) {
            String raw = annotations.get(SessionReusableKubernetesSandboxClient.LAST_USED_ANNOTATION);
            if (raw != null && !raw.isBlank()) {
                try {
                    return Long.parseLong(raw.trim());
                } catch (NumberFormatException ignored) {
                    // 注解被写坏时退回 creationTimestamp，不让坏数据阻止清理。
                }
            }
        }
        String created = metadata.getCreationTimestamp();
        if (created == null || created.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(created).toEpochMilli();
        } catch (Exception ignored) {
            return null;
        }
    }
}
