package com.md.agentplatform.server.sandbox;

import com.md.agentplatform.server.config.SandboxProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * 会话快照过滤规则的热更新入口。
 *
 * <p>每次上传/恢复快照都从当前 {@link Environment} 重新绑定
 * {@code agent-platform.sandbox.snapshot.*}，因此 Nacos 发布新配置后下一次快照操作立即生效，
 * 不需要重启服务；{@link SandboxProperties} 里的默认值只在配置缺失时兜底。
 */
@Component
public class SnapshotFilterPolicy {

    private static final Logger log = LoggerFactory.getLogger(SnapshotFilterPolicy.class);
    private static final String PREFIX = "agent-platform.sandbox.snapshot";

    private final Environment environment;
    private final SandboxProperties fallback;
    private volatile String lastFingerprint = "";

    public SnapshotFilterPolicy(Environment environment, SandboxProperties fallback) {
        this.environment = environment;
        this.fallback = fallback;
    }

    public Policy current() {
        PolicyConfig bound = null;
        try {
            bound = Binder.get(environment)
                    .bind(PREFIX, Bindable.of(PolicyConfig.class))
                    .orElse(null);
        } catch (RuntimeException error) {
            log.warn("[sandbox] 读取快照过滤配置失败，使用启动兜底配置: {}", error.getMessage());
        }
        SandboxProperties.Snapshot defaults = fallback.getSnapshot();
        List<String> allowed = bound != null && bound.getAllowedPaths() != null
                ? List.copyOf(bound.getAllowedPaths())
                : List.copyOf(defaults.getAllowedPaths() == null ? List.of() : defaults.getAllowedPaths());
        List<String> excluded = bound != null && bound.getExcludePaths() != null
                ? List.copyOf(bound.getExcludePaths())
                : List.copyOf(defaults.getExcludePaths() == null ? List.of() : defaults.getExcludePaths());
        long maxHydrate = bound != null && bound.getMaxHydrateBytes() != null
                ? bound.getMaxHydrateBytes() : defaults.getMaxHydrateBytes();
        Policy policy = new Policy(allowed, excluded, maxHydrate);
        logIfChanged(policy);
        return policy;
    }

    private void logIfChanged(Policy policy) {
        String fingerprint = policy.allowedPaths() + "|" + policy.excludePaths() + "|"
                + policy.maxHydrateBytes();
        if (Objects.equals(lastFingerprint, fingerprint)) {
            return;
        }
        lastFingerprint = fingerprint;
        log.info("[sandbox] 快照过滤规则生效: allowed={} exclude={} maxHydrateBytes={}",
                policy.allowedPaths(), policy.excludePaths(), policy.maxHydrateBytes());
    }

    /** 当前生效的过滤规则快照；一次上传或恢复全程使用同一份规则，避免中途配置变化造成半包。 */
    public record Policy(List<String> allowedPaths, List<String> excludePaths, long maxHydrateBytes) {
        public static Policy unrestricted() {
            return new Policy(List.of(), List.of(), 0L);
        }
    }

    /** 只绑定过滤相关字段；tos 等其它配置在这里不使用。 */
    public static class PolicyConfig {
        private List<String> allowedPaths;
        private List<String> excludePaths;
        private Long maxHydrateBytes;

        public List<String> getAllowedPaths() {
            return allowedPaths;
        }

        public void setAllowedPaths(List<String> allowedPaths) {
            this.allowedPaths = allowedPaths;
        }

        public List<String> getExcludePaths() {
            return excludePaths;
        }

        public void setExcludePaths(List<String> excludePaths) {
            this.excludePaths = excludePaths;
        }

        public Long getMaxHydrateBytes() {
            return maxHydrateBytes;
        }

        public void setMaxHydrateBytes(Long maxHydrateBytes) {
            this.maxHydrateBytes = maxHydrateBytes;
        }
    }
}
