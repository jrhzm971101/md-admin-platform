package com.md.agentplatform.model.runtime.model;

/**
 * 平台级 run 执行状态。
 *
 * <p>这里描述的是“平台是否仍持有一次执行”，与 trace 里用于展示链路结果的
 * {@code RUNNING / DONE / ERROR} 不是同一个词表。trace 可以被采样、异步归档甚至在队列满时丢弃；
 * 执行状态必须同步、可抢占、可审计，因此两者刻意不复用。
 */
public enum AgentRunExecutionStatus {

    /** 正在执行。 */
    RUNNING,

    /** 框架等待用户或审批人处理工具调用；会话仍被该 run 占用。 */
    WAITING_APPROVAL,

    /**
     * 已收到取消请求，但执行线程尚未确认退出。
     *
     * <p>取消必须先经过这一状态再进入 {@link #CANCELLED}，这样“谁在什么时候请求停止”
     * 和“执行是否真的停止”是两个可分开核查的事实。
     */
    CANCEL_REQUESTED,

    /** 执行已按成功语义收口。 */
    DONE,

    /** 执行异常收口。 */
    FAILED,

    /** 取消已被执行方确认。 */
    CANCELLED,

    /** owner 失联且租约过期，由恢复流程判定为遗留执行。 */
    ORPHANED;

    public boolean terminal() {
        return this == DONE || this == FAILED || this == CANCELLED || this == ORPHANED;
    }

    /**
     * 是否仍占用同一会话。
     *
     * <p>等待审批也算占用：否则用户可以在旧工具调用尚未裁决时再发一轮，
     * 两个 run 会同时修改同一份会话状态。
     */
    public boolean occupiesSession() {
        return !terminal();
    }

    /**
     * 当前状态能否流转到目标状态。
     *
     * <p>状态机不接受同状态“重入”：心跳、重复查询不是状态转换；重复命令应由调用方做幂等处理。
     * 终止状态不允许再变化，尤其不能把 {@code CANCELLED} 事后改成 {@code DONE}。
     */
    public boolean canTransitionTo(AgentRunExecutionStatus next) {
        if (next == null) {
            return false;
        }
        return switch (this) {
            case RUNNING -> next == WAITING_APPROVAL
                    || next == CANCEL_REQUESTED
                    || next == DONE
                    || next == FAILED
                    || next == ORPHANED;
            case WAITING_APPROVAL -> next == RUNNING
                    || next == CANCEL_REQUESTED
                    || next == DONE
                    || next == FAILED
                    || next == ORPHANED;
            case CANCEL_REQUESTED -> next == CANCELLED
                    || next == DONE
                    || next == FAILED;
            case DONE, FAILED, CANCELLED, ORPHANED -> false;
        };
    }

    public static AgentRunExecutionStatus parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("执行状态不能为空");
        }
        try {
            return valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知的执行状态: " + raw, e);
        }
    }
}
