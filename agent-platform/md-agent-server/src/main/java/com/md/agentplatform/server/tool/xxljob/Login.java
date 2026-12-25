package com.md.agentplatform.server.tool.xxljob;

import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.config.EnvironmentProperties;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.util.List;

/**
 * 登录外部 XXL-Job Admin，并返回管理接口所需的 Cookie payload。
 */
@Component
@PlatformTool
public class Login extends AbstractXxlJobTool {

    private static final String LOGIN_PATH = "/login";

    @Tool(
            name = "xxl-job-login",
            description = """
                    登录外部 XXL-JOB Admin 控制台，获取 XXL_JOB_LOGIN_IDENTITY 登录态。
                    参数 environment 对应环境目录中的 xxljob 分组。
                    """
    )
    public String login(
            @ToolParam(name = "environment", description = "环境名，如 cameroon-uat") String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance) {
        EnvironmentProperties.XxlJob xxljob;
        try {
            xxljob = environmentRegistry.xxljob(environment);
        } catch (IllegalArgumentException e) {
            return "[xxl-job-login] 参数错误: " + e.getMessage();
        }

        logger.info("xxl-job-login called, environment:{}, consoleUrl:{}",
                environment, xxljob.getConsoleUrl());
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            headers.set("x-requested-with", "XMLHttpRequest");

            MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
            body.add("userName", xxljob.getUsername() == null ? "" : xxljob.getUsername().trim());
            body.add("password", xxljob.getPassword() == null ? "" : xxljob.getPassword());

            ResponseEntity<String> response = restTemplate.postForEntity(
                    buildUrl(xxljob.getConsoleUrl(), LOGIN_PATH),
                    new HttpEntity<>(body, headers),
                    String.class);

            if (!response.getStatusCode().is2xxSuccessful()) {
                return "[xxl-job-login] 请求失败, HTTP " + response.getStatusCode()
                        + ", body: " + response.getBody();
            }
            String loginIdentity = extractLoginIdentity(
                    response.getHeaders().get(HttpHeaders.SET_COOKIE));
            if (loginIdentity == null) {
                return "[xxl-job-login] 登录失败（未返回登录态 Cookie）: " + response.getBody();
            }
            return "[xxl-job-login] 登录成功, loginIdentity:\n" + loginIdentity;
        } catch (Exception e) {
            logger.error("xxl-job-login 异常, environment:{}, error:{}",
                    environment, e.getMessage(), e);
            return "[xxl-job-login] 登录异常: " + e.getMessage();
        }
    }

    private String extractLoginIdentity(List<String> setCookies) {
        if (setCookies == null || setCookies.isEmpty()) {
            return null;
        }
        for (String cookie : setCookies) {
            if (cookie == null) {
                continue;
            }
            for (String part : cookie.split(";")) {
                String[] kv = part.trim().split("=", 2);
                if (kv.length == 2 && LOGIN_COOKIE_NAME.equals(kv[0].trim())) {
                    return kv[1].trim();
                }
            }
        }
        return null;
    }
}
