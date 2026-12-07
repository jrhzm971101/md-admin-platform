package com.md.agentplatform.server.tool.schedule;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.model.schedule.request.AgentScheduleUpsertRequest;
import com.md.agentplatform.model.schedule.response.AgentScheduleRunView;
import com.md.agentplatform.model.schedule.response.AgentScheduleValidationView;
import com.md.agentplatform.model.schedule.response.AgentScheduleView;
import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.schedule.ScheduleAdminService;
import com.md.agentplatform.server.schedule.ScheduleToolContext;
import com.md.agentplatform.server.util.JsonUtil;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.stereotype.Component;

/**
 * 让 Agent 通过自然语言维护定时任务的原生工具。
 *
 * <p>工具只调用与页面相同的 ScheduleAdminService。actor 与当前 Agent 由
 * RuntimeContext 注入，模型无法伪造任务归属或替其他 Agent 创建任务。
 */
@Component
@PlatformTool
public class AgentScheduleTool {

    private final ScheduleAdminService schedules;

    public AgentScheduleTool(ScheduleAdminService schedules) {
        this.schedules = schedules;
    }

    @Tool(
            name = "agent-schedule-list",
            description = "列出当前用户为当前 Agent 创建的定时任务，包括状态、Cron 和下次执行时间。",
            readOnly = true,
            concurrencySafe = true)
    public String list(ScheduleToolContext context) {
        if (context == null || context.actor() == null || context.actor().isBlank()) {
            return error("缺少可信的用户上下文，不能查询定时任务");
        }
        ArrayNode items = JsonUtil.newArray();
        for (AgentScheduleView view : schedules.listOwned(context.actor(), context.agentName())) {
            items.add(toJson(view));
        }
        ObjectNode result = JsonUtil.newObject();
        result.put("success", true);
        result.set("items", items);
        return JsonUtil.stringify(result);
    }

    @Tool(
            name = "agent-schedule-validate",
            description = """
                    校验定时任务配置并返回未来 5 次触发时间。
                    在创建、暂停或删除任务前，先调用本工具把规则和执行时间告诉用户。
                    scheduleMode 仅支持 CRON / FIXED_RATE / FIXED_DELAY。
                    Cron 使用 Quartz 格式，例如每天 9 点：0 0 9 * * ?。
                    """,
            readOnly = true,
            concurrencySafe = true)
    public String validate(
            @ToolParam(name = "displayName", description = "任务展示名，例如：每日风险日报")
            String displayName,
            @ToolParam(name = "taskText", description = "每次触发时交给 Agent 的任务指令")
            String taskText,
            @ToolParam(name = "scheduleMode", description = "CRON / FIXED_RATE / FIXED_DELAY")
            String scheduleMode,
            @ToolParam(name = "cronExpression", description = "Quartz Cron；scheduleMode=CRON 时必填")
            String cronExpression,
            @ToolParam(name = "fixedIntervalMs", description = "固定频率或固定延迟的毫秒数")
            Long fixedIntervalMs,
            @ToolParam(name = "sessionPolicy", description = "PER_RUN / SAME_DAY / STABLE，默认 SAME_DAY")
            String sessionPolicy,
            ScheduleToolContext context) {
        Context checked = requireContext(context);
        if (checked.error() != null) {
            return checked.error();
        }
        try {
            AgentScheduleUpsertRequest request = request(
                    displayName, taskText, scheduleMode, cronExpression,
                    fixedIntervalMs, sessionPolicy);
            AgentScheduleValidationView result = schedules.validate(request, checked.agentName());
            ObjectNode json = JsonUtil.newObject();
            json.put("success", result.valid());
            json.put("valid", result.valid());
            json.put("zoneId", result.normalizedZoneId());
            ArrayNode violations = json.putArray("violations");
            result.violations().forEach(violations::add);
            ArrayNode next = json.putArray("nextFireTimesMs");
            result.nextFireTimesMs().forEach(next::add);
            return JsonUtil.stringify(json);
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    @Tool(
            name = "agent-schedule-create",
            description = """
                    为当前 Agent 创建并启用一个定时任务。
                    这是写操作，执行前必须让用户确认任务名称、Cron/间隔、时区和任务指令。
                    创建成功后返回 scheduleKey 与平台页面链接。
                    """,
            readOnly = false)
    public String create(
            @ToolParam(name = "displayName", description = "任务展示名")
            String displayName,
            @ToolParam(name = "taskText", description = "每次触发时交给 Agent 的任务指令")
            String taskText,
            @ToolParam(name = "scheduleMode", description = "CRON / FIXED_RATE / FIXED_DELAY")
            String scheduleMode,
            @ToolParam(name = "cronExpression", description = "Quartz Cron；scheduleMode=CRON 时必填")
            String cronExpression,
            @ToolParam(name = "fixedIntervalMs", description = "固定频率或固定延迟的毫秒数")
            Long fixedIntervalMs,
            @ToolParam(name = "sessionPolicy", description = "PER_RUN / SAME_DAY / STABLE，默认 SAME_DAY")
            String sessionPolicy,
            ScheduleToolContext context) {
        Context checked = requireContext(context);
        if (checked.error() != null) {
            return checked.error();
        }
        try {
            AgentScheduleView created = schedules.create(
                    request(displayName, taskText, scheduleMode, cronExpression,
                            fixedIntervalMs, sessionPolicy),
                    checked.actor(),
                    checked.agentName(),
                    true);
            ObjectNode result = toJson(created);
            result.put("success", true);
            result.put("pageUrl", "/schedules/" + created.scheduleKey());
            return JsonUtil.stringify(result);
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    @Tool(
            name = "agent-schedule-control",
            description = """
                    暂停、恢复、停用、删除或立即执行当前用户创建的定时任务。
                    action 支持 PAUSE / RESUME / DISABLE / DELETE / RUN_NOW。
                    所有动作都是写操作，执行前必须取得用户确认。
                    """,
            readOnly = false)
    public String control(
            @ToolParam(name = "scheduleKey", description = "定时任务 business key，例如 sch-20261207-abcd")
            String scheduleKey,
            @ToolParam(name = "action", description = "PAUSE / RESUME / DISABLE / DELETE / RUN_NOW")
            String action,
            ScheduleToolContext context) {
        Context checked = requireContext(context);
        if (checked.error() != null) {
            return checked.error();
        }
        try {
            schedules.requireOwned(scheduleKey, checked.actor());
            String normalized = action == null ? "" : action.trim().toUpperCase();
            ObjectNode result = JsonUtil.newObject();
            result.put("success", true);
            result.put("scheduleKey", scheduleKey);
            result.put("action", normalized);
            switch (normalized) {
                case "PAUSE" -> result.set("schedule", toJson(
                        schedules.pause(scheduleKey, checked.actor())));
                case "RESUME" -> result.set("schedule", toJson(
                        schedules.resume(scheduleKey, checked.actor())));
                case "DISABLE" -> result.set("schedule", toJson(
                        schedules.disable(scheduleKey, checked.actor())));
                case "DELETE" -> {
                    schedules.delete(scheduleKey, checked.actor());
                    result.put("deleted", true);
                }
                case "RUN_NOW" -> result.set("run", runJson(
                        schedules.runNow(scheduleKey, checked.actor())));
                default -> {
                    return error("不支持的 action: " + action);
                }
            }
            result.put("pageUrl", "/schedules/" + scheduleKey);
            return JsonUtil.stringify(result);
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    private static AgentScheduleUpsertRequest request(
            String displayName,
            String taskText,
            String scheduleMode,
            String cronExpression,
            Long fixedIntervalMs,
            String sessionPolicy) {
        String mode = scheduleMode == null ? "CRON" : scheduleMode.trim().toUpperCase();
        return new AgentScheduleUpsertRequest(
                displayName,
                null,
                null,
                null,
                taskText,
                mode,
                cronExpression,
                "FIXED_RATE".equals(mode) ? fixedIntervalMs : null,
                "FIXED_DELAY".equals(mode) ? fixedIntervalMs : null,
                0L,
                "Asia/Shanghai",
                "DO_NOTHING",
                "SKIP",
                sessionPolicy,
                30 * 60 * 1000L);
    }

    private static Context requireContext(ScheduleToolContext context) {
        if (context == null || context.actor() == null || context.actor().isBlank()) {
            return new Context(null, null, error("缺少可信的用户上下文，不能创建定时任务"));
        }
        if (context.actor().startsWith("schedule:")) {
            return new Context(null, null, error("定时任务执行过程中不能继续创建定时任务"));
        }
        if (context.agentName() == null || context.agentName().isBlank()) {
            return new Context(null, null, error("缺少当前 Agent 标识"));
        }
        return new Context(context.actor(), context.agentName(), null);
    }

    private static ObjectNode toJson(AgentScheduleView view) {
        ObjectNode node = JsonUtil.newObject();
        node.put("scheduleKey", view.scheduleKey());
        node.put("displayName", view.displayName());
        node.put("agentName", view.agentName());
        node.put("scheduleMode", view.scheduleMode());
        node.put("cronExpression", view.cronExpression());
        node.put("fixedRateMs", view.fixedRateMs());
        node.put("fixedDelayMs", view.fixedDelayMs());
        node.put("zoneId", view.zoneId());
        node.put("state", view.state());
        node.put("nextFireAtMs", view.nextFireAtMs());
        node.put("lastRunAtMs", view.lastRunAtMs());
        node.put("lastRunStatus", view.lastRunStatus());
        return node;
    }

    private static ObjectNode runJson(AgentScheduleRunView run) {
        ObjectNode node = JsonUtil.newObject();
        node.put("scheduleRunId", run.scheduleRunId());
        node.put("traceRunId", run.traceRunId());
        node.put("status", run.status());
        node.put("message", "任务已提交执行");
        return node;
    }

    private static String error(String message) {
        ObjectNode node = JsonUtil.newObject();
        node.put("success", false);
        node.put("error", message == null || message.isBlank() ? "未知错误" : message);
        return JsonUtil.stringify(node);
    }

    private record Context(String actor, String agentName, String error) {
    }
}
