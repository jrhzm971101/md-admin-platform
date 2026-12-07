package com.md.agentplatform.model.schedule.response;

import java.util.List;

/** 保存或启用前的校验结果，以及后续触发时间预览。 */
public record AgentScheduleValidationView(
        boolean valid,
        List<String> violations,
        List<Long> nextFireTimesMs,
        String normalizedZoneId) {
}
