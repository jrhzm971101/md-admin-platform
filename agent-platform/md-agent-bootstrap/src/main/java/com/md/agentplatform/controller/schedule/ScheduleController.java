package com.md.agentplatform.controller.schedule;

import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import com.md.agentplatform.model.schedule.request.AgentScheduleUpsertRequest;
import com.md.agentplatform.model.schedule.request.ScheduleRunNowRequest;
import com.md.agentplatform.model.schedule.response.AgentScheduleRunPage;
import com.md.agentplatform.model.schedule.response.AgentScheduleValidationView;
import com.md.agentplatform.model.schedule.response.AgentScheduleView;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.server.dataaccess.ResourceAuthorizationException;
import com.md.agentplatform.server.schedule.ScheduleAdminService;
import com.md.agentplatform.server.schedule.ScheduleExecutionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** 定时任务管理与手工触发入口。 */
@RestController
@RequestMapping("/api/schedules")
public class ScheduleController {

    private final ScheduleAdminService schedules;
    private final ScheduleExecutionService executions;
    private final DataRoleAccessService authorization;

    public ScheduleController(
            ScheduleAdminService schedules,
            ScheduleExecutionService executions,
            DataRoleAccessService authorization) {
        this.schedules = schedules;
        this.executions = executions;
        this.authorization = authorization;
    }

    @GetMapping
    public Mono<PageResult<AgentScheduleView>> list(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String agentName,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return blocking(() -> {
            authorization.requirePermission(jwt, "agent:use");
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            return schedules.listPage(
                    keyword,
                    state,
                    agentName,
                    page,
                    size,
                    authorization.grantedKeys(access, DataRoleResourceType.SCHEDULE),
                    access.superAdmin() ? null : authorization.username(access));
        });
    }

    @GetMapping("/{scheduleKey}")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SCHEDULE', #scheduleKey)")
    public Mono<ResponseEntity<?>> detail(
            @PathVariable String scheduleKey,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            authorization.requirePermission(jwt, "agent:use");
            var entity = schedules.find(scheduleKey);
            return entity == null
                    ? ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "定时任务不存在: " + scheduleKey))
                    : ResponseEntity.ok(AgentScheduleView.of(entity));
        });
    }

    @PostMapping("/validate")
    public Mono<AgentScheduleValidationView> validate(
            @RequestBody AgentScheduleUpsertRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            authorization.requirePermission(jwt, "agent:use");
            if (request.agentName() != null && !request.agentName().isBlank()) {
                authorization.requireAgentInvocation(jwt, request.agentName());
            }
            return schedules.validate(request, null);
        });
    }

    @PostMapping
    public Mono<ResponseEntity<?>> create(
            @RequestBody AgentScheduleUpsertRequest request,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            try {
                authorization.requirePermission(jwt, "agent:use");
                authorization.requireAgentInvocation(jwt, request.agentName());
                String actor = authorization.actor(jwt, operator);
                return ResponseEntity.ok(schedules.create(request, actor, null, false));
            } catch (Exception e) {
                return failure(e);
            }
        });
    }

    @PutMapping("/{scheduleKey}")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SCHEDULE', #scheduleKey)")
    public Mono<ResponseEntity<?>> update(
            @PathVariable String scheduleKey,
            @RequestBody AgentScheduleUpsertRequest request,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            try {
                authorization.requireAgentInvocation(jwt, request.agentName());
                return ResponseEntity.ok(schedules.update(
                        scheduleKey, request, authorization.actor(jwt, operator)));
            } catch (Exception e) {
                return failure(e);
            }
        });
    }

    @DeleteMapping("/{scheduleKey}")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SCHEDULE', #scheduleKey)")
    public Mono<ResponseEntity<?>> delete(
            @PathVariable String scheduleKey,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            try {
                schedules.delete(scheduleKey, authorization.actor(jwt, operator));
                return ResponseEntity.ok(Map.of("deleted", scheduleKey));
            } catch (Exception e) {
                return failure(e);
            }
        });
    }

    @PostMapping("/{scheduleKey}/enable")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SCHEDULE', #scheduleKey)")
    public Mono<ResponseEntity<?>> enable(
            @PathVariable String scheduleKey,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return control(scheduleKey, "enable", operator, jwt);
    }

    @PostMapping("/{scheduleKey}/pause")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SCHEDULE', #scheduleKey)")
    public Mono<ResponseEntity<?>> pause(
            @PathVariable String scheduleKey,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return control(scheduleKey, "pause", operator, jwt);
    }

    @PostMapping("/{scheduleKey}/resume")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SCHEDULE', #scheduleKey)")
    public Mono<ResponseEntity<?>> resume(
            @PathVariable String scheduleKey,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return control(scheduleKey, "resume", operator, jwt);
    }

    @PostMapping("/{scheduleKey}/disable")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SCHEDULE', #scheduleKey)")
    public Mono<ResponseEntity<?>> disable(
            @PathVariable String scheduleKey,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return control(scheduleKey, "disable", operator, jwt);
    }

    @PostMapping("/{scheduleKey}/run")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SCHEDULE', #scheduleKey)")
    public Mono<ResponseEntity<?>> runNow(
            @PathVariable String scheduleKey,
            @RequestBody(required = false) ScheduleRunNowRequest request,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            try {
                authorization.requirePermission(jwt, "agent:use");
                return ResponseEntity.accepted().body(
                        schedules.runNow(scheduleKey, authorization.actor(jwt, operator)));
            } catch (Exception e) {
                return failure(e);
            }
        });
    }

    @GetMapping("/{scheduleKey}/next-fire-times")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SCHEDULE', #scheduleKey)")
    public Mono<List<Long>> nextFireTimes(
            @PathVariable String scheduleKey,
            @RequestParam(defaultValue = "5") int count,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            authorization.requirePermission(jwt, "agent:use");
            return schedules.nextFireTimes(scheduleKey, count);
        });
    }

    @GetMapping("/{scheduleKey}/runs")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SCHEDULE', #scheduleKey)")
    public Mono<AgentScheduleRunPage> runs(
            @PathVariable String scheduleKey,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "10") int limit,
            @RequestParam(defaultValue = "0") int offset,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            authorization.requirePermission(jwt, "agent:use");
            return executions.listRuns(scheduleKey, status, limit, offset);
        });
    }

    private Mono<ResponseEntity<?>> control(
            String scheduleKey,
            String action,
            String operator,
            Jwt jwt) {
        return blocking(() -> {
            try {
                String actor = authorization.actor(jwt, operator);
                AgentScheduleView view = switch (action) {
                    case "enable" -> schedules.enable(scheduleKey, actor);
                    case "pause" -> schedules.pause(scheduleKey, actor);
                    case "resume" -> schedules.resume(scheduleKey, actor);
                    case "disable" -> schedules.disable(scheduleKey, actor);
                    default -> throw new IllegalArgumentException("未知动作: " + action);
                };
                return ResponseEntity.ok(view);
            } catch (Exception e) {
                return failure(e);
            }
        });
    }

    private static ResponseEntity<?> failure(Exception e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        HttpStatus status = e instanceof ResourceAuthorizationException
                ? HttpStatus.FORBIDDEN
                : message.contains("不存在") ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(Map.of("error", message));
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}
