package com.md.agentplatform.server.schedule;

import java.time.ZoneId;
import java.util.Set;

/** 定时任务模块的闭集词表。 */
public final class ScheduleConstants {

    public static final String JOB_GROUP = "md-agent-schedule";
    public static final String JOB_PREFIX = "schedule:";
    public static final String DEFAULT_ZONE = "Asia/Shanghai";
    public static final long DEFAULT_TIMEOUT_MS = 30 * 60 * 1000L;
    public static final long MIN_INTERVAL_MS = 60_000L;
    public static final int DEFAULT_LIMIT = 100;
    public static final int MAX_SCHEDULES_PER_ACTOR = 100;
    public static final int MAX_SCHEDULES_PER_AGENT = 20;

    public static final Set<String> MODES = Set.of("CRON", "FIXED_RATE", "FIXED_DELAY");
    public static final Set<String> STATES = Set.of("DISABLED", "ENABLED", "PAUSED", "SYNC_ERROR");
    public static final Set<String> CONCURRENCY = Set.of("SKIP", "PARALLEL");
    public static final Set<String> SESSION_POLICIES = Set.of("PER_RUN", "SAME_DAY", "STABLE");
    public static final Set<String> MISFIRE_POLICIES = Set.of("DO_NOTHING", "FIRE_ONCE");

    private ScheduleConstants() {
    }

    public static ZoneId zoneOf(String raw) {
        return ZoneId.of(raw == null || raw.isBlank() ? DEFAULT_ZONE : raw.trim());
    }
}
