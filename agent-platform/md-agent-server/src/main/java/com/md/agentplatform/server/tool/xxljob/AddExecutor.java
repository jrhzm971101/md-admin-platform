package com.md.agentplatform.server.tool.xxljob;

import com.fasterxml.jackson.databind.JsonNode;
import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * 在外部 XXL-Job Admin 中新增执行器。
 */
@Component
@PlatformTool
public class AddExecutor extends AbstractXxlJobTool {

    private static final String JOB_GROUP_SAVE_PATH = "/jobgroup/save";

    @Tool(
            name = "add-executor",
            description = "在外部 XXL-JOB Admin 中新增执行器（JobGroup）。"
    )
    public String add(
            @ToolParam(name = "environment", description = "环境名，如 cameroon-uat") String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "loginIdentity", description = "XXL_JOB_LOGIN_IDENTITY payload") String loginIdentity,
            @ToolParam(name = "appname", description = "执行器 AppName") String appname,
            @ToolParam(name = "title", description = "执行器名称") String title,
            @ToolParam(name = "addressType", description = "0=自动注册，1=手动录入，默认 1") String addressType,
            @ToolParam(name = "addressList", description = "手动录入时的执行器地址列表") String addressList) {
        try {
            HttpHeaders headers = formHeaders(loginIdentity);
            MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
            body.add("appname", appname == null ? "" : appname.trim());
            body.add("title", title == null ? "" : title.trim());
            body.add("addressType", defaultIfBlank(addressType, "1"));
            body.add("addressList", addressList == null ? "" : addressList.trim());

            ResponseEntity<String> response = restTemplate.postForEntity(
                    buildUrl(consoleUrlOf(environment), JOB_GROUP_SAVE_PATH),
                    new HttpEntity<>(body, headers),
                    String.class);
            return result("add-executor", title, response);
        } catch (Exception e) {
            logger.error("add-executor 异常, appname:{}, error:{}", appname, e.getMessage(), e);
            return "[add-executor] 创建异常: " + e.getMessage();
        }
    }

    private static HttpHeaders formHeaders(String loginIdentity) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        headers.set(HttpHeaders.COOKIE, "XXL_JOB_LOGIN_IDENTITY=" + loginIdentity);
        headers.set("x-requested-with", "XMLHttpRequest");
        return headers;
    }

    private String result(String tool, String label, ResponseEntity<String> response) {
        if (!response.getStatusCode().is2xxSuccessful()) {
            return "[" + tool + "] 请求失败, HTTP " + response.getStatusCode();
        }
        try {
            JsonNode root = objectMapper.readTree(response.getBody());
            return root.path("code").asInt(-1) == 200
                    ? "[" + tool + "] 创建成功: " + label
                    : "[" + tool + "] 创建失败: " + response.getBody();
        } catch (Exception e) {
            return response.getBody();
        }
    }
}
