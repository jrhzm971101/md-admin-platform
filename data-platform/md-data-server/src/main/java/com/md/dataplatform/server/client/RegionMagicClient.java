package com.md.dataplatform.server.client;

import com.md.dataplatform.server.config.MetricSyncProperties.Region;
import com.md.dataplatform.server.config.RegionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 区域 Magic API 客户端 —— 跨区域取数的唯一通道。
 *
 * <p>与参考实现（agent-platform 的 MagicApiDataSearchTool）的三点关键差异：
 *
 * <ul>
 *   <li><b>有超时</b>（由 metricSyncRestClient 装配）。无超时的客户端在网络半挂时只会永远卡住，
 *       而"卡住"在监控上看起来和"没事干"一模一样。</li>
 *   <li><b>结构化返回</b>，不再是裸 String。返回体结构不符预期时抛异常，
 *       而不是把"解析失败"和"确实没有数据"混成同一个空结果。</li>
 *   <li><b>截断可探测</b>：请求 limit+1 行，并读取上游自报的 total，任一超限即判定数据不完整。</li>
 * </ul>
 */
@Component
public class RegionMagicClient {

    private static final Logger logger = LoggerFactory.getLogger(RegionMagicClient.class);

    private final RestClient restClient;
    private final RegionRegistry regionRegistry;

    public RegionMagicClient(RestClient metricSyncRestClient, RegionRegistry regionRegistry) {
        this.restClient = metricSyncRestClient;
        this.regionRegistry = regionRegistry;
    }

    /**
     * 在指定区域执行 SELECT。
     *
     * @param projectCode 站点编码，决定用哪个区域的 Magic API 与数据源
     * @param sql         只读 SQL（调用方负责只允许 SELECT）
     */
    public MagicQueryResult query(String projectCode, String sql) {
        Region region = regionRegistry.region(projectCode);

        Map<String, String> body = new LinkedHashMap<>();
        body.put("dataSource", region.getDataSource());
        body.put("sql", sql);

        Instant startedAt = Instant.now();
        String raw;
        try {
            raw = restClient.post()
                    .uri(region.getMagicUrl())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            throw new MagicPayloadException("Magic API 返回 HTTP " + e.getStatusCode()
                    + "（区域 " + projectCode + "），body 前缀: " + prefix(e.getResponseBodyAsString()));
        } catch (RestClientException e) {
            throw new MagicPayloadException("Magic API 调用失败（区域 " + projectCode + "，"
                    + region.getMagicUrl() + "）: " + e.getMessage());
        }

        long costMillis = Duration.between(startedAt, Instant.now()).toMillis();
        MagicQueryResult result = MagicResponseParser.parse(raw);
        logger.info("magic 查询完成: 区域={}, 行数={}, 自报总数={}, 耗时={}ms",
                projectCode, result.rows().size(), result.declaredTotal(), costMillis);
        return result;
    }

    private static String prefix(String text) {
        if (text == null) {
            return "(null)";
        }
        String compact = text.replaceAll("\\s+", " ").trim();
        return compact.length() > 600 ? compact.substring(0, 600) + "..." : compact;
    }
}
