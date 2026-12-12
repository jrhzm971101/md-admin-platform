package com.md.dataplatform.server.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

/**
 * 指标同步装配。
 *
 * <p>这里显式设置连接/读超时。对照参考实现（agent-platform 的 Magic 工具用裸 RestTemplate）：
 * 没有超时的客户端在网络半挂时不会报错，只会**永远卡住**，
 * 而"同步线程卡住"在监控上表现和"同步没事干"一模一样。
 */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(MetricSyncProperties.class)
public class MetricSyncConfig {

    @Bean
    public RestClient metricSyncRestClient(
            MetricSyncProperties properties,
            RestClient.Builder builder) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.getHttp().getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.getHttp().getReadTimeout());

        return builder
                .requestFactory(requestFactory)
                .build();
    }
}
