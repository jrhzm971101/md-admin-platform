package com.md.agentplatform.model.runtime.request;

/**
 * 取消一次 run 的请求。
 *
 * <p>{@code userId} 只在安全关闭的本地控制台模式下作为兜底身份；安全开启时
 * 控制器始终使用 JWT subject，不能由请求体替换执行所有者。
 */
public record CancelRunRequest(String userId, String reason) {
}
