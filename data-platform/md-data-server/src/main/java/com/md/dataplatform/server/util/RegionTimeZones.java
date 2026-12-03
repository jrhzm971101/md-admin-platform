package com.md.dataplatform.server.util;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * 区域本地墙上时间 ↔ UTC 的换算。
 *
 * <p>两个区域都不实行夏令时（Uganda EAT = UTC+3、Ghana GMT = UTC+0），
 * 所以换算本身是常量偏移；但**仍然走 ZoneId**，不手写 +3 ——
 * 因为「现在没有夏令时」不等于「永远不会有」，而写死偏移造成的错误是静默的。
 */
public final class RegionTimeZones {

    private RegionTimeZones() {
    }

    /** 本地墙上时间 → UTC 墙上时间（用于事实表的 *_utc 列）。 */
    public static LocalDateTime toUtc(LocalDateTime localWallClock, ZoneId zone) {
        if (localWallClock == null) {
            return null;
        }
        return localWallClock.atZone(zone).withZoneSameInstant(ZoneId.of("UTC")).toLocalDateTime();
    }

    /** 区域"今天"（业务日）。跨区域比较时不要用本机默认时区的 LocalDate.now()。 */
    public static LocalDate today(ZoneId zone) {
        return LocalDate.now(zone);
    }

    /**
     * 本地墙上时间 → 带偏移的 ISO 字符串（如 {@code 2026-09-22T00:00:00+03:00}）。
     *
     * <p>专供 ES 写入。ES 的 {@code date} 字段遇到不带偏移的 {@code "2026-09-22 00:00:00"}
     * 会**静默按 UTC 解析** —— Uganda 的业务日会整体前移 3 小时，按日聚合直接串桶。
     * 因此本层只产出带偏移的形式，配合 mapping 的 {@code strict_date_optional_time}：
     * 一旦有人退化成不带偏移的写法，写入会直接报错而不是悄悄错。
     */
    public static String toIsoOffsetString(LocalDateTime localWallClock, ZoneId zone) {
        if (localWallClock == null) {
            return null;
        }
        return localWallClock.atZone(zone).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    /**
     * 「今天往前数 N 天」的日期列表（升序，含今天）。
     *
     * <p>用于：① 首次同步的初始窗口；② 窗口被截断时按天拆分重查。
     */
    public static List<LocalDate> recentDays(ZoneId zone, int lookbackDays) {
        LocalDate today = today(zone);
        LocalDate start = today.minusDays(Math.max(lookbackDays, 0));
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate day = start; !day.isAfter(today); day = day.plusDays(1)) {
            days.add(day);
        }
        return days;
    }
}
