package com.md.agentplatform.server.sandbox;

import com.md.agentplatform.server.config.SandboxProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.extensions.sandbox.kubernetes.KubernetesSandbox;
import io.agentscope.extensions.sandbox.kubernetes.KubernetesSandboxClient;
import io.agentscope.extensions.sandbox.kubernetes.KubernetesSandboxClientOptions;
import io.agentscope.extensions.sandbox.kubernetes.KubernetesSandboxState;
import io.agentscope.extensions.sandbox.kubernetes.client.crd.SandboxClaim;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxErrorCode;
import io.agentscope.harness.agent.sandbox.SandboxException;
import io.agentscope.harness.agent.sandbox.SandboxState;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.client.KubernetesClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 按 SESSION 复用存活 SandboxClaim 的 Kubernetes SandboxClient。
 *
 * <p>框架默认的 {@link KubernetesSandbox#shutdown()} 会 terminate 并删除 SandboxClaim；
 * 而 SESSION 隔离的预期是「同一会话的下一轮继续复用同一个沙箱」。本类在创建/恢复沙箱时
 * 把 state 的 {@code claimOwned} 置为 false，使框架的 release 只关闭连接、不再删除 claim。
 * 同时通过 {@link #LAST_USED_ANNOTATION} 记录最近使用时间，由 {@link SandboxIdleCleanupJob}
 * 按空闲超时回收。
 *
 * <p>持久化 state 在 claim 被空闲清理后会指向一个不存在的 claim；{@link #resume(SandboxState)}
 * 会在调用框架 resume 之前先做一次轻量 GET，确认 claim 不存在就立刻失败，让
 * SandboxManager 快速回退到「新建沙箱 + TOS 快照恢复」，避免原先等待 30 秒 claim 解析超时。
 */
public class SessionReusableKubernetesSandboxClient extends KubernetesSandboxClient {

    private static final Logger log = LoggerFactory.getLogger(SessionReusableKubernetesSandboxClient.class);

    /** SandboxClaim 上记录最近一次使用时间的 annotation（epoch millis）。 */
    public static final String LAST_USED_ANNOTATION = "md-agent-platform/last-used-at";

    /** 活跃调用期间刷新最近使用时间的节流间隔，避免每个文件操作都打一次 K8s API。 */
    private static final long TOUCH_THROTTLE_MS = 60_000L;

    private final KubernetesClient kubernetesClient;
    private final SandboxProperties properties;

    public SessionReusableKubernetesSandboxClient(
            KubernetesSandboxClientOptions defaultOptions,
            KubernetesClient kubernetesClient,
            SandboxProperties properties) {
        super(defaultOptions);
        this.kubernetesClient = kubernetesClient;
        this.properties = properties;
    }

    @Override
    public Sandbox create(
            WorkspaceSpec workspaceSpec,
            SandboxSnapshotSpec snapshotSpec,
            KubernetesSandboxClientOptions options) {
        return wrapForSessionReuse(super.create(workspaceSpec, snapshotSpec, options));
    }

    @Override
    public Sandbox resume(SandboxState state) {
        if (!(state instanceof KubernetesSandboxState k8sState)) {
            return super.resume(state);
        }
        ensureClaimExists(k8sState);
        return wrapForSessionReuse(super.resume(state));
    }

    private Sandbox wrapForSessionReuse(Sandbox sandbox) {
        if (!(sandbox instanceof KubernetesSandbox k8sSandbox)) {
            return sandbox;
        }
        if (!(k8sSandbox.getState() instanceof KubernetesSandboxState state)) {
            return k8sSandbox;
        }
        // Shutdown 只关闭客户端连接，不再删除 SandboxClaim；claim 的生命周期由空闲清理任务管理。
        state.setClaimOwned(false);

        AtomicLong lastTouchAt = new AtomicLong(0L);
        Runnable touch = () -> {
            long now = System.currentTimeMillis();
            long previous = lastTouchAt.get();
            if (now - previous >= TOUCH_THROTTLE_MS && lastTouchAt.compareAndSet(previous, now)) {
                touchClaim(state, now);
            }
        };
        touch.run();
        return new SessionScopedKubernetesSandbox(state, k8sSandbox.getSdkSandbox(), touch);
    }

    private void ensureClaimExists(KubernetesSandboxState state) {
        String namespace = namespaceOf(state);
        String claimName = state.getClaimName();
        if (isBlank(namespace) || isBlank(claimName)) {
            throw new SandboxException.SandboxRuntimeException(
                    SandboxErrorCode.WORKSPACE_START_ERROR,
                    "SESSION sandbox state is missing namespace/claimName");
        }
        try {
            SandboxClaim claim = kubernetesClient.resources(SandboxClaim.class)
                    .inNamespace(namespace)
                    .withName(claimName)
                    .get();
            if (claim == null
                    || (claim.getMetadata() != null
                    && claim.getMetadata().getDeletionTimestamp() != null)) {
                throw new SandboxException.SandboxRuntimeException(
                        SandboxErrorCode.WORKSPACE_START_ERROR,
                        "SESSION sandbox claim no longer exists: " + namespace + "/" + claimName);
            }
        } catch (SandboxException e) {
            throw e;
        } catch (Exception e) {
            throw new SandboxException.SandboxRuntimeException(
                    SandboxErrorCode.WORKSPACE_START_ERROR,
                    "Failed to check SESSION sandbox claim " + namespace + "/" + claimName
                            + ": " + e.getMessage(),
                    e);
        }
    }

    private void touchClaim(KubernetesSandboxState state, long now) {
        String namespace = namespaceOf(state);
        String claimName = state.getClaimName();
        if (isBlank(namespace) || isBlank(claimName)) {
            return;
        }
        try {
            kubernetesClient.resources(SandboxClaim.class)
                    .inNamespace(namespace)
                    .withName(claimName)
                    .edit(claim -> {
                        ObjectMeta metadata = claim.getMetadata();
                        if (metadata == null) {
                            metadata = new ObjectMeta();
                            claim.setMetadata(metadata);
                        }
                        Map<String, String> annotations = metadata.getAnnotations();
                        if (annotations == null) {
                            annotations = new HashMap<>();
                            metadata.setAnnotations(annotations);
                        }
                        annotations.put(LAST_USED_ANNOTATION, Long.toString(now));
                        return claim;
                    });
        } catch (Exception e) {
            // 注解刷新失败不应影响业务调用；清理任务会退回到 creationTimestamp。
            log.debug("[sandbox-session] failed to touch claim {}/{}: {}",
                    namespace, claimName, e.getMessage());
        }
    }

    private String namespaceOf(KubernetesSandboxState state) {
        if (!isBlank(state.getNamespace())) {
            return state.getNamespace();
        }
        return properties != null ? properties.getNamespace() : null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 保留框架 KubernetesSandbox 的命令/快照/恢复能力，只改写 shutdown 语义：
     * 释放时不上报删除 claim，让同一 session 的下一轮可以快速 resume。
     */
    private static final class SessionScopedKubernetesSandbox extends KubernetesSandbox {

        private final Runnable touch;

        private SessionScopedKubernetesSandbox(
                KubernetesSandboxState state,
                io.agentscope.extensions.sandbox.kubernetes.client.Sandbox sdkSandbox,
                Runnable touch) {
            super(state, sdkSandbox);
            this.touch = touch;
            state.setClaimOwned(false);
        }

        @Override
        public void shutdown() {
            getSdkSandbox().closeConnection();
        }

        @Override
        protected ExecResult doExec(RuntimeContext runtimeContext, String command, int timeoutSeconds)
                throws Exception {
            touch.run();
            return super.doExec(runtimeContext, command, timeoutSeconds);
        }

        @Override
        protected InputStream doPersistWorkspace() throws Exception {
            touch.run();
            return super.doPersistWorkspace();
        }

        @Override
        protected void doHydrateWorkspace(InputStream archive) throws Exception {
            touch.run();
            super.doHydrateWorkspace(archive);
        }
    }
}
