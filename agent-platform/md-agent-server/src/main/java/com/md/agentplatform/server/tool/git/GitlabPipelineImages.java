package com.md.agentplatform.server.tool.git;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.util.JsonUtil;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从 GitLab 流水线 Job 日志中提取 CICD docker build 产出的镜像引用。
 *
 * <p>测试环境 Rancher 与 CMR 镜像仓库隔离，Rancher 使用的镜像来自 CICD 流水线。
 * 该工具只读：先列出流水线 Job，再读取构建相关 Job 的 trace（最近 120 KB），
 * 从 docker build/tag/push 等输出行中提取完整镜像引用，交给
 * {@code rancher-update-component-image} 的 {@code image} 参数使用。
 */
@Component
@PlatformTool
public class GitlabPipelineImages extends AbstractGitlabTool {

    private static final String TOOL = "gitlab-pipeline-images";
    private static final int TRACE_TAIL_CHARS = 120_000;
    private static final int MAX_EVIDENCE_CHARS = 320;
    private static final int DEFAULT_MAX_JOBS = 20;
    private static final int HARD_MAX_JOBS = 50;

    private static final Pattern BUILD_JOB = Pattern.compile(
            "(?i)(build|docker|image|package|push|release|compile|构建|打包)");
    private static final Pattern IMAGE_LINE = Pattern.compile(
            "(?i)(docker\\s+(build|tag|push)|successfully tagged|successfully built|--tag|\\s-t\\s|"
                    + "\\bIMAGE(?:_TAG|_NAME|_URL|_REF)?\\s*[=:]|"
                    + "\\b(CI_)?REGISTRY_IMAGE\\b|\\bBUILD_IMAGE\\b|dockerfile)");
    /** 带仓库路径 / registry 端口的完整引用，如 registry.example.com:5000/team/app:135。 */
    private static final Pattern FULL_IMAGE = Pattern.compile(
            "([A-Za-z0-9][A-Za-z0-9._-]*(?::[0-9]{2,5})?/[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)*"
                    + "(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}|@sha256:[0-9a-fA-F]{64}))");
    /** 可能省略 registry 的短引用，如 app:135。 */
    private static final Pattern SHORT_IMAGE = Pattern.compile(
            "(?<![A-Za-z0-9._/-])([a-z0-9][a-z0-9._-]{1,100}:[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})");

    @Autowired
    private GitlabWorkspaceManager workspaceManager;

    @Tool(
            name = "gitlab-pipeline-images",
            description = """
                    从 GitLab CI/CD 流水线的 Job 日志中提取 docker build / tag / push 产出的镜像引用。
                    测试环境 Rancher 与 CMR 镜像仓库隔离，Rancher 使用的镜像来自 CICD 流水线；本工具用于
                    在只知道项目与流水线号时，拿到可直接传给 rancher-update-component-image 的完整 image。

                    参数说明:
                    - environment: 环境名（必填），如 cameroon-test；GitLab 地址与鉴权从环境目录 gitlab 分组读取
                    - projectId: GitLab 项目 ID / 路径 / 已登记别名（必填），如 1367、mtn/lms、lms
                    - pipelineId: 流水线 ID / URL（必填），可先用 gitlab-pipelines 按分支或提交查找
                    - maxJobs: 最多扫描多少个 Job 的日志（选填，默认 20，最大 50）

                    返回 JSON:
                    - pipeline: pipelineId、ref、sha、status、webUrl
                    - images[]: image（完整镜像引用）、jobId、jobName、stage、evidence（命中的日志行）
                    - scannedJobs[]: 实际扫描过的 Job 列表
                    - jobs[]: 流水线 Job 概览（名称、阶段、状态）

                    行为说明:
                    - 只读工具，不修改流水线、仓库或镜像
                    - 只读取最近 120 KB 的 Job 日志，优先扫描名称/阶段含 build/docker/image/package 的 Job
                    - 若 images 为空，按 jobs 中的 Job 名称确认构建任务，或向用户确认流水线实际推送的镜像地址
                    - 镜像可能来自多 Job，且短引用可能是省略 registry 的形式；写入 Rancher 前必须让用户确认完整引用
                    """
    )
    public String images(
            @ToolParam(name = "environment", description = "环境名（必填），如 cameroon-test") String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "projectId", description = "GitLab 项目 ID / 路径 / 别名（必填），如 1367、mtn/lms") String projectId,
            @ToolParam(name = "pipelineId", description = "流水线 ID 或 URL（必填），如 109478") String pipelineId,
            @ToolParam(name = "maxJobs", description = "最多扫描多少个 Job 的日志（选填，默认 20，最大 50）") String maxJobs) {
        logger.info("gitlab-pipeline-images called, environment:{}, projectId:{}, pipelineId:{}, maxJobs:{}",
                environment, projectId, pipelineId, maxJobs);

        String configError = checkConfig(TOOL, environment);
        if (configError != null) {
            return configError;
        }
        if (!notBlank(projectId)) {
            return "[" + TOOL + "] 参数缺失: projectId 必填";
        }
        if (!notBlank(pipelineId)) {
            return "[" + TOOL + "] 参数缺失: pipelineId 必填；可先用 gitlab-pipelines 按分支或提交查询";
        }
        int limit = parseLimit(maxJobs);
        try {
            GitlabWorkspaceManager.Project project = workspaceManager.resolveProject(environment, projectId);
            GitlabWorkspaceManager.Pipeline pipeline =
                    workspaceManager.pipeline(environment, project, pipelineId);

            URI jobsUri = uri(environment,
                    "/projects/" + encodeProject(String.valueOf(project.id()))
                            + "/pipelines/" + pipeline.id() + "/jobs",
                    List.of("per_page=100", "include_retried=true"));
            JsonNode jobsJson = get(environment, jobsUri);
            List<Job> jobs = new ArrayList<>();
            if (jobsJson != null && jobsJson.isArray()) {
                for (JsonNode node : jobsJson) {
                    int id = node.path("id").asInt(0);
                    if (id <= 0) {
                        continue;
                    }
                    jobs.add(new Job(id,
                            node.path("name").asText(""),
                            node.path("stage").asText(""),
                            node.path("status").asText(""),
                            node.path("web_url").asText("")));
                }
            }
            List<Job> ordered = new ArrayList<>(jobs);
            ordered.sort(Comparator.comparingInt((Job job) -> BUILD_JOB
                    .matcher(job.name() + " " + job.stage()).find() ? 0 : 1));

            Map<String, ImageHit> hits = new LinkedHashMap<>();
            List<Job> scanned = new ArrayList<>();
            for (Job job : ordered) {
                if (scanned.size() >= limit) {
                    break;
                }
                scanned.add(job);
                String trace;
                try {
                    URI traceUri = uri(environment,
                            "/projects/" + encodeProject(String.valueOf(project.id()))
                                    + "/jobs/" + job.id() + "/trace",
                            List.of());
                    trace = getText(environment, traceUri);
                } catch (HttpStatusCodeException e) {
                    logger.debug("gitlab-pipeline-images job {} trace 读取失败: {}", job.id(),
                            e.getStatusCode());
                    continue;
                }
                extractImages(trace, job, hits);
            }

            ObjectNode result = JsonUtil.newObject();
            result.put("success", true);
            result.put("projectId", project.id());
            result.put("projectPath", project.pathWithNamespace());
            result.put("pipelineId", pipeline.id());
            result.put("ref", pipeline.ref());
            result.put("sha", pipeline.sha());
            result.put("pipelineStatus", pipeline.status());
            result.put("webUrl", pipeline.webUrl());
            result.put("scannedJobCount", scanned.size());
            ArrayNode images = result.putArray("images");
            for (ImageHit hit : hits.values()) {
                ObjectNode item = images.addObject();
                item.put("image", hit.image());
                item.put("jobId", hit.job().id());
                item.put("jobName", hit.job().name());
                item.put("stage", hit.job().stage());
                item.put("evidence", hit.evidence());
            }
            ArrayNode scannedNodes = result.putArray("scannedJobs");
            for (Job job : scanned) {
                ObjectNode item = scannedNodes.addObject();
                item.put("jobId", job.id());
                item.put("name", job.name());
                item.put("stage", job.stage());
                item.put("status", job.status());
            }
            ArrayNode jobNodes = result.putArray("jobs");
            for (Job job : jobs) {
                ObjectNode item = jobNodes.addObject();
                item.put("jobId", job.id());
                item.put("name", job.name());
                item.put("stage", job.stage());
                item.put("status", job.status());
                item.put("webUrl", job.webUrl());
            }
            result.put("note", hits.isEmpty()
                    ? "未在已扫描 Job 日志中识别到镜像引用；请检查 jobs 列表确认构建 Job，或让用户提供流水线推送的完整镜像"
                    : "镜像引用来自 Job 日志匹配结果；写入 Rancher 前必须向用户确认完整 image 引用");
            return JsonUtil.stringify(result);
        } catch (HttpStatusCodeException e) {
            return describeHttpError(TOOL, e, "pipeline=" + pipelineId + ", project=" + projectId);
        } catch (IllegalArgumentException e) {
            return "[" + TOOL + "] ❌ " + e.getMessage();
        } catch (Exception e) {
            logger.error("gitlab-pipeline-images 异常, environment:{}, projectId:{}, pipelineId:{}, error:{}",
                    environment, projectId, pipelineId, e.getMessage(), e);
            return "[" + TOOL + "] 查询异常: " + e.getMessage();
        }
    }

    private static void extractImages(String trace, Job job, Map<String, ImageHit> hits) {
        if (trace == null || trace.isBlank()) {
            return;
        }
        String tail = trace.length() > TRACE_TAIL_CHARS
                ? trace.substring(trace.length() - TRACE_TAIL_CHARS) : trace;
        for (String rawLine : tail.split("\\r?\\n")) {
            String line = rawLine.replaceAll("\\u001b\\[[0-9;]*m", "").trim();
            if (line.isEmpty() || !IMAGE_LINE.matcher(line).find()) {
                continue;
            }
            List<String> matches = new ArrayList<>();
            Matcher full = FULL_IMAGE.matcher(line);
            while (full.find()) {
                matches.add(clean(full.group(1)));
            }
            if (matches.isEmpty()) {
                Matcher shortRef = SHORT_IMAGE.matcher(line);
                while (shortRef.find()) {
                    String candidate = clean(shortRef.group(1));
                    if (looksLikeImage(candidate)) {
                        matches.add(candidate);
                    }
                }
            }
            String evidence = line.length() > MAX_EVIDENCE_CHARS
                    ? line.substring(0, MAX_EVIDENCE_CHARS) + "…" : line;
            for (String image : matches) {
                if (image.length() < 4 || image.length() > 400 || !looksLikeImage(image)) {
                    continue;
                }
                hits.putIfAbsent(image.toLowerCase(Locale.ROOT) + "|" + job.id(),
                        new ImageHit(image, job, evidence));
            }
        }
    }

    private static boolean looksLikeImage(String candidate) {
        if (candidate == null || candidate.isBlank()
                || candidate.startsWith("sha256:") || candidate.contains("://")
                || candidate.endsWith(":") || candidate.endsWith("/")) {
            return false;
        }
        int colon = candidate.lastIndexOf(':');
        return colon > 0 && colon < candidate.length() - 1;
    }

    private static String clean(String value) {
        String result = value == null ? "" : value.trim();
        while (!result.isEmpty() && ".,;)]}\"'".indexOf(result.charAt(result.length() - 1)) >= 0) {
            result = result.substring(0, result.length() - 1);
        }
        while (!result.isEmpty() && "([{\"'".indexOf(result.charAt(0)) >= 0) {
            result = result.substring(1);
        }
        return result;
    }

    private static int parseLimit(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_MAX_JOBS;
        }
        try {
            return Math.max(1, Math.min(HARD_MAX_JOBS, Integer.parseInt(value.trim())));
        } catch (NumberFormatException error) {
            return DEFAULT_MAX_JOBS;
        }
    }

    private record Job(int id, String name, String stage, String status, String webUrl) {
    }

    private record ImageHit(String image, Job job, String evidence) {
    }
}
