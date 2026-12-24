package com.md.agentplatform.server.tool.container.image;

/** 可以安全修改 Pod 模板镜像的工作负载；不修改直接运行的 Pod、ReplicaSet 或 Job。 */
public enum ImageWorkload {
    DEPLOYMENT("deployment", "/apis/apps/v1/namespaces/%s/deployments/%s"),
    STATEFULSET("statefulset", "/apis/apps/v1/namespaces/%s/statefulsets/%s"),
    DAEMONSET("daemonset", "/apis/apps/v1/namespaces/%s/daemonsets/%s"),
    CRONJOB("cronjob", "/apis/batch/v1/namespaces/%s/cronjobs/%s");

    final String value;
    final String pathTemplate;

    ImageWorkload(String value, String pathTemplate) {
        this.value = value;
        this.pathTemplate = pathTemplate;
    }

    public String value() {
        return value;
    }

    public String pathTemplate() {
        return pathTemplate;
    }

    public static ImageWorkload from(String raw) {
        String value = raw == null || raw.isBlank() ? DEPLOYMENT.value : raw.trim().toLowerCase();
        for (ImageWorkload workload : values()) {
            if (workload.value.equals(value)) {
                return workload;
            }
        }
        return null;
    }
}
