package com.md.agentplatform.server.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 外部 XXL-Job 管理工具的查询参数。
 *
 * <p>这里只保留调用其他 XXL-Job Admin 所需的 pageList 默认值；
 * 平台自身不再注册 XXL 执行器，也不再读取 Admin 地址或 AccessToken。
 */
@Component
@Data
@ConfigurationProperties(prefix = "xxl.job")
public class XxlJobProperties {

    private Page page = new Page();

    @Data
    public static class Page {
        private String jobGroup = "2";
        private String triggerStatus = "-1";
        private String start = "0";
        private String length = "10";
    }
}
