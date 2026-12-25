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
 * 按执行器查询外部 XXL-Job Admin 中的任务。
 */
@Component
@PlatformTool
public class SelectJobByExecutor extends AbstractXxlJobTool {

    private static final String PAGE_LIST_PATH = "/jobinfo/pageList";

    @Tool(
            name = "select-job-by-executor",
            description = "查询外部 XXL-JOB Admin 指定执行器下的任务列表。"
    )
    public String query(
            @ToolParam(name = "environment", description = "环境名，如 cameroon-uat") String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "loginIdentity", description = "XXL_JOB_LOGIN_IDENTITY payload") String loginIdentity,
            @ToolParam(name = "jobGroup", description = "执行器组 ID") String jobGroup,
            @ToolParam(name = "triggerStatus", description = "-1 全部、0 停止、1 运行") String triggerStatus,
            @ToolParam(name = "executorHandler", description = "JobHandler 名称过滤") String executorHandler) {
        try {
            XxlJobProperties.Page page = xxlJobProperties.getPage();
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            headers.set(HttpHeaders.COOKIE, buildCookie(loginIdentity));

            MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
            body.add("jobGroup", defaultIfBlank(jobGroup, page.getJobGroup()));
            body.add("triggerStatus", defaultIfBlank(triggerStatus, page.getTriggerStatus()));
            body.add("start", page.getStart());
            body.add("length", page.getLength());
            if (executorHandler != null && !executorHandler.isBlank()) {
                body.add("executorHandler", executorHandler.trim());
            }

            ResponseEntity<String> response = restTemplate.postForEntity(
                    buildUrl(consoleUrlOf(environment), PAGE_LIST_PATH),
                    new HttpEntity<>(body, headers), String.class);
            return formatResult(response);
        } catch (Exception e) {
            return "[select-job-by-executor] 查询异常: " + e.getMessage();
        }
    }

    private String formatResult(ResponseEntity<String> response) throws Exception {
        if (!response.getStatusCode().is2xxSuccessful()) {
            return "[select-job-by-executor] 请求失败, HTTP " + response.getStatusCode();
        }
        JsonNode root = objectMapper.readTree(response.getBody());
        JsonNode data = root.path("data");
        StringBuilder result = new StringBuilder("[select-job-by-executor] 共 ")
                .append(root.path("recordsFiltered").asInt(root.path("recordsTotal").asInt(0)))
                .append(" 个任务");
        if (!data.isArray() || data.isEmpty()) {
            return result.append("\n(无任务)").toString();
        }
        result.append(", 本次返回 ").append(data.size()).append(" 个:\n");
        for (JsonNode job : data) {
            result.append("\n---\n")
                    .append("id: ").append(job.path("id").asText()).append('\n')
                    .append("任务描述: ").append(job.path("jobDesc").asText()).append('\n')
                    .append("JobHandler: ").append(job.path("executorHandler").asText()).append('\n')
                    .append("Cron: ").append(job.path("scheduleConf").asText()).append('\n')
                    .append("状态: ").append(job.path("triggerStatus").asInt() == 1 ? "运行中" : "已停止")
                    .append('\n')
                    .append("作者: ").append(job.path("author").asText()).append('\n');
        }
        return result.toString();
    }
}
