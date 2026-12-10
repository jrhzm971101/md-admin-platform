package com.md.agentplatform.server.tool.xxljob;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.server.config.EnvironmentRegistry;
import com.md.agentplatform.server.config.XxlJobProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.client.RestTemplate;

/**
 * 外部 XXL-Job Admin 工具公共基类。
 */
public abstract class AbstractXxlJobTool {

    protected final Logger logger = LoggerFactory.getLogger(getClass());
    protected static final String LOGIN_COOKIE_NAME = "XXL_JOB_LOGIN_IDENTITY";

    @Autowired
    protected XxlJobProperties xxlJobProperties;

    @Autowired
    protected EnvironmentRegistry environmentRegistry;

    protected final RestTemplate restTemplate = new RestTemplate();
    protected final ObjectMapper objectMapper = new ObjectMapper();

    protected String consoleUrlOf(String environment) {
        return environmentRegistry.xxljob(environment).getConsoleUrl();
    }

    protected String buildCookie(String loginIdentity) {
        return LOGIN_COOKIE_NAME + "=" + (loginIdentity == null ? "" : loginIdentity.trim());
    }

    protected String buildUrl(String consoleUrl, String path) {
        String base = consoleUrl == null ? "" : consoleUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + path;
    }

    protected static String defaultIfBlank(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }
}
