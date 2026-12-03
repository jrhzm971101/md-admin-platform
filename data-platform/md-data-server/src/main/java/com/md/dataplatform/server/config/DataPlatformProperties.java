package com.md.dataplatform.server.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 数据平台业务配置。
 *
 * <pre>
 * data-platform:
 *   name: 数据平台
 *   schema: md-data-platform
 * </pre>
 */
@Data
@ConfigurationProperties(prefix = "data-platform")
public class DataPlatformProperties {

    /** 平台展示名。 */
    private String name = "data-platform";

    /** 归属库名（每平台各自库，跨服务不共享表）。连接目标与 agent-platform 对齐，库名不同。 */
    private String schema = "md-data-platform";
}
