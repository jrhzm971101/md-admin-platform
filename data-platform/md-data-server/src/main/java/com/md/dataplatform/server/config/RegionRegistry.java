package com.md.dataplatform.server.config;

import com.md.dataplatform.server.config.MetricSyncProperties.Region;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 区域目录：站点编码 → 远端接入信息（Magic API 地址 / 数据源 / 时区）。
 *
 * <p>启动时**全量校验**已启用的区域：缺 magicUrl、缺 dataSource、时区无法解析一律直接失败。
 * 理由：这三项任一缺失都会让同步任务表现成"跑成功了但一行没写"，
 * 而"安静地不干活"是这类系统最难查的故障。
 */
@Component
public class RegionRegistry {

    private static final Logger logger = LoggerFactory.getLogger(RegionRegistry.class);

    private final MetricSyncProperties properties;
    private final Map<String, ZoneId> zones = new LinkedHashMap<>();

    public RegionRegistry(MetricSyncProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    void validate() {
        for (Map.Entry<String, Region> entry : properties.getRegions().entrySet()) {
            String projectCode = entry.getKey();
            Region region = entry.getValue();
            if (!region.isEnabled()) {
                logger.info("区域 {} 已停用，跳过校验（该区域的指标将不被同步，其告警一律按'数据未就绪'处理）",
                        projectCode);
                continue;
            }
            requireText(projectCode, "magic-url", region.getMagicUrl());
            requireText(projectCode, "data-source", region.getDataSource());
            requireText(projectCode, "tz", region.getTz());
            zones.put(projectCode, parseZone(projectCode, region.getTz()));
        }
        if (!zones.isEmpty()) {
            logger.info("指标同步已启用区域: {}", zones.keySet());
        }
    }

    /** 已启用区域（按配置顺序）。 */
    public List<String> enabledProjectCodes() {
        List<String> codes = new ArrayList<>();
        for (Map.Entry<String, Region> entry : properties.getRegions().entrySet()) {
            if (entry.getValue().isEnabled()) {
                codes.add(entry.getKey());
            }
        }
        return codes;
    }

    /** 取区域配置；未配置或已停用均抛异常（调用方必须处理，不许静默跳过）。 */
    public Region region(String projectCode) {
        Region region = properties.getRegions().get(projectCode);
        if (region == null) {
            throw new IllegalArgumentException("未配置的区域: " + projectCode
                    + "，已配置: " + properties.getRegions().keySet());
        }
        if (!region.isEnabled()) {
            throw new IllegalStateException("区域已停用: " + projectCode);
        }
        return region;
    }

    /** 区域时区，用于本地墙上时间 ↔ UTC 的换算。 */
    public ZoneId zone(String projectCode) {
        ZoneId zone = zones.get(projectCode);
        if (zone == null) {
            throw new IllegalStateException("区域 " + projectCode + " 未启用或未通过启动校验，无可用时区");
        }
        return zone;
    }

    private static void requireText(String projectCode, String field, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "区域 " + projectCode + " 缺少必填配置 data-platform.metric-sync.regions."
                            + projectCode + "." + field);
        }
    }

    private static ZoneId parseZone(String projectCode, String tz) {
        try {
            return ZoneId.of(tz.trim());
        } catch (RuntimeException e) {
            throw new IllegalStateException("区域 " + projectCode + " 的时区无法解析: " + tz
                    + "（应为 IANA 时区名，如 Africa/Kampala）", e);
        }
    }
}
