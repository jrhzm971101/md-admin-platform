package com.md.agentplatform.server.config;

import com.volcengine.ark.runtime.service.ArkService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * RAG 视觉理解使用独立的 ArkService 配置，避免未来聊天模型与 RAG 视觉模型凭据/超时互相影响。
 */
@Configuration
public class RagVisionArkConfig {

    @Bean("ragVisionArkService")
    public ArkService ragVisionArkService(
            RagMultimodalProperties properties,
            ModelConfigProperties modelProperties) {
        String apiKey = firstNonBlank(
                properties.getVisionApiKey(),
                modelProperties.getEmbeddingApiKey(),
                modelProperties.getApiKey());
        Duration timeout = Duration.ofMillis(Math.max(1_000, properties.getVisionTimeoutMs()));
        return ArkService.builder()
                .apiKey(apiKey == null ? "" : apiKey)
                .baseUrl(properties.getVisionBaseUrl())
                .timeout(timeout)
                .callTimeout(timeout)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }
}
