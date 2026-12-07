package com.md.agentplatform.controller.schedule;

import com.md.agentplatform.model.schedule.response.AgentScheduleRunView;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.server.dataaccess.ResourceAuthorizationException;
import com.md.agentplatform.server.schedule.ScheduleAdminService;
import com.md.agentplatform.server.schedule.ScheduleExecutionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Map;

/** 定时任务单次运行详情与取消。 */
@RestController
@RequestMapping("/api/schedule-runs")
public class ScheduleRunController {

    private final ScheduleExecutionService executions;
    private final ScheduleAdminService schedules;
    private final DataRoleAccessService authorization;

    public ScheduleRunController(
            ScheduleExecutionService executions,
            ScheduleAdminService schedules,
            DataRoleAccessService authorization) {
        this.executions = executions;
        this.schedules = schedules;
        this.authorization = authorization;
    }

    @GetMapping("/{scheduleRunId}")
    public Mono<ResponseEntity<?>> detail(
            @PathVariable String scheduleRunId,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            AgentScheduleRunView view = executions.getRun(scheduleRunId);
            if (view == null) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("error", "运行记录不存在: " + scheduleRunId));
            }
            try {
                requireScheduleAccess(jwt, view.scheduleKey());
                return ResponseEntity.ok(view);
            } catch (Exception e) {
                return failure(e);
            }
        });
    }

    @PostMapping("/{scheduleRunId}/cancel")
    public Mono<ResponseEntity<?>> cancel(
            @PathVariable String scheduleRunId,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            AgentScheduleRunView view = executions.getRun(scheduleRunId);
            if (view == null) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("error", "运行记录不存在: " + scheduleRunId));
            }
            try {
                requireScheduleAccess(jwt, view.scheduleKey());
                boolean accepted = executions.cancelRun(
                        scheduleRunId, authorization.actor(jwt, operator));
                return accepted
                        ? ResponseEntity.accepted().body(Map.of("cancelRequested", true))
                        : ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(Map.of("error", "当前运行已结束或无法取消"));
            } catch (Exception e) {
                return failure(e);
            }
        });
    }

    private static <T> Mono<T> blocking(java.util.function.Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }

    private void requireScheduleAccess(Jwt jwt, String scheduleKey) {
        var schedule = schedules.find(scheduleKey);
        if (schedule == null) {
            throw new IllegalArgumentException("定时任务不存在: " + scheduleKey);
        }
        authorization.requireResource(
                authorization.snapshot(jwt),
                com.md.agentplatform.model.dataaccess.model.DataRoleResourceType.SCHEDULE,
                scheduleKey,
                schedule.getCreatedBy());
    }

    private static ResponseEntity<?> failure(Exception e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        HttpStatus status = e instanceof ResourceAuthorizationException
                ? HttpStatus.FORBIDDEN
                : message.contains("不存在") ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
