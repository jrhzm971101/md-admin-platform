package com.md.agentplatform.server.tool.xxljob;

import com.fasterxml.jackson.databind.JsonNode;
import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.config.XxlJobProperties;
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
 * 查询外部 XXL-Job Admin 的执行器。
 */
@Component
@PlatformTool
public class SelectAllExecutor extends AbstractXxlJobTool {

    private static final String JOB_GROUP_PAGE_LIST_PATH = "/jobgroup/pageList";

    @Tool(
            name = "select-all-executor",
            description = "查询外部 XXL-JOB Admin 中已注册的执行器列表。"
    )
    public String query(
            @ToolParam(name = "environment", description = "环境名，如 cameroon-uat") String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "loginIdentity", description = "XXL_JOB_LOGIN_IDENTITY payload") String loginIdentity,
            @ToolParam(name = "appname", description = "执行器 AppName 过滤") String appname,
            @ToolParam(name = "title", description = "执行器名称过滤") String title) {
        try {
            XxlJobProperties.Page page = xxlJobProperties.getPage();
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            headers.set(HttpHeaders.COOKIE, buildCookie(loginIdentity));
            headers.set("x-requested-with", "XMLHttpRequest");

            MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
            body.add("appname", appname == null ? "" : appname.trim());
            body.add("title", title == null ? "" : title.trim());
            body.add("start", page.getStart());
            body.add("length", page.getLength());

            ResponseEntity<String> response = restTemplate.postForEntity(
                    buildUrl(consoleUrlOf(environment), JOB_GROUP_PAGE_LIST_PATH),
                    new HttpEntity<>(body, headers), String.class);
            return formatResult(response);
        } catch (Exception e) {
            return "[select-all-executor] 查询异常: " + e.getMessage();
        }
    }

    private String formatResult(ResponseEntity<String> response) throws Exception {
        if (!response.getStatusCode().is2xxSuccessful()) {
            return "[select-all-executor] 请求失败, HTTP " + response.getStatusCode();
        }
        JsonNode root = objectMapper.readTree(response.getBody());
        JsonNode data = root.path("data");
        StringBuilder result = new StringBuilder("[select-all-executor] 共 ")
                .append(root.path("recordsFiltered").asInt(root.path("recordsTotal").asInt(0)))
                .append(" 个执行器");
        if (!data.isArray() || data.isEmpty()) {
            return result.append("\n(无执行器)").toString();
        }
        result.append(", 本次返回 ").append(data.size()).append(" 个:\n");
        for (JsonNode group : data) {
            result.append("\n---\n")
                    .append("id: ").append(group.path("id").asText()).append('\n')
                    .append("AppName: ").append(group.path("appname").asText()).append('\n')
                    .append("名称: ").append(group.path("title").asText()).append('\n')
                    .append("注册方式: ").append(group.path("addressType").asInt() == 0 ? "自动注册" : "手动录入")
                    .append('\n')
                    .append("地址列表: ").append(group.path("addressList").asText()).append('\n');
        }
        return result.toString();
    }
}
