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
 * 在外部 XXL-Job Admin 中新增任务。
 */
@Component
@PlatformTool
public class AddJob extends AbstractXxlJobTool {

    private static final String JOB_INFO_ADD_PATH = "/jobinfo/add";

    @Tool(
            name = "add-job",
            description = "在外部 XXL-JOB Admin 中新增定时任务。"
    )
    public String add(
            @ToolParam(name = "environment", description = "环境名，如 cameroon-uat") String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "loginIdentity", description = "XXL_JOB_LOGIN_IDENTITY payload") String loginIdentity,
            @ToolParam(name = "jobGroup", description = "执行器 ID") String jobGroup,
            @ToolParam(name = "jobDesc", description = "任务描述") String jobDesc,
            @ToolParam(name = "executorHandler", description = "JobHandler 名称") String executorHandler,
            @ToolParam(name = "scheduleType", description = "CRON/FIX_RATE/FIX_DELAY/NONE") String scheduleType,
            @ToolParam(name = "scheduleConf", description = "调度表达式") String scheduleConf,
            @ToolParam(name = "author", description = "作者") String author,
            @ToolParam(name = "executorParam", description = "任务参数") String executorParam) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            headers.set(HttpHeaders.COOKIE, buildCookie(loginIdentity));
            headers.set("x-requested-with", "XMLHttpRequest");

            MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
            body.add("jobGroup", jobGroup == null ? "" : jobGroup.trim());
            body.add("jobDesc", jobDesc == null ? "" : jobDesc.trim());
            body.add("author", author == null ? "" : author.trim());
            body.add("alarmEmail", "");
            body.add("scheduleType", defaultIfBlank(scheduleType, "CRON"));
            body.add("scheduleConf", scheduleConf == null ? "" : scheduleConf.trim());
            body.add("glueType", "BEAN");
            body.add("executorHandler", executorHandler == null ? "" : executorHandler.trim());
            body.add("executorParam", executorParam == null ? "" : executorParam.trim());
            body.add("executorRouteStrategy", "FIRST");
            body.add("childJobId", "");
            body.add("misfireStrategy", "DO_NOTHING");
            body.add("executorBlockStrategy", "SERIAL_EXECUTION");
            body.add("executorTimeout", "0");
            body.add("executorFailRetryCount", "0");

            ResponseEntity<String> response = restTemplate.postForEntity(
                    buildUrl(consoleUrlOf(environment), JOB_INFO_ADD_PATH),
                    new HttpEntity<>(body, headers),
                    String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                return "[add-job] 请求失败, HTTP " + response.getStatusCode();
            }
            JsonNode root = objectMapper.readTree(response.getBody());
            return root.path("code").asInt(-1) == 200
                    ? "[add-job] 任务创建成功: " + jobDesc
                    : "[add-job] 创建失败: " + response.getBody();
        } catch (Exception e) {
            logger.error("add-job 异常, jobDesc:{}, error:{}", jobDesc, e.getMessage(), e);
            return "[add-job] 创建异常: " + e.getMessage();
        }
    }
}
