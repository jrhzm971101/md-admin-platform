package com.md.agentplatform.model.schedule.request;

/** 手工触发请求；actor 以服务端身份为准，请求体不接收用户 ID。 */
public record ScheduleRunNowRequest(String reason) {
}
