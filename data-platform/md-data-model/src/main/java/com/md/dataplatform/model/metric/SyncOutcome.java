package com.md.dataplatform.model.metric;

/**
 * 一次同步的结果摘要（用于日志与运维端点回显）。
 *
 * @param projectCode 站点
 * @param grain       粒度
 * @param target      链路
 * @param fetched     从源侧拉到的行数
 * @param written     实际写入目标侧的行数
 * @param truncated   是否触达 LIMIT 上限（true 时状态一律按失败处理）
 * @param status      SUCCESS / PARTIAL / FAILED / SKIPPED
 * @param message     人话摘要（失败原因、跳过原因）
 */
public record SyncOutcome(String projectCode,
                          Grain grain,
                          SyncTarget target,
                          int fetched,
                          int written,
                          boolean truncated,
                          String status,
                          String message) {

    public boolean ok() {
        return "SUCCESS".equals(status);
    }
}
