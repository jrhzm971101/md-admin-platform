package com.md.agentplatform.server.config;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.JsonpMapper;
import co.elastic.clients.transport.ElasticsearchTransport;
import co.elastic.clients.transport.instrumentation.OpenTelemetryForElasticsearch;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import io.opentelemetry.api.OpenTelemetry;
import org.elasticsearch.client.RestClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Elasticsearch Java Client 9.x 自带 OTel instrumentation，但必须先交给 Transport。
 *
 * <p>这里只替换 Transport，RestClient 连接、TLS、Health 和 Repository 仍复用 Boot 的配置。
 * 不采集 search body，避免把知识库正文写入链路系统。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass({ElasticsearchClient.class, OpenTelemetryForElasticsearch.class})
public class ElasticsearchOtelConfig {

    @Bean
    @ConditionalOnMissingBean(ElasticsearchTransport.class)
    public ElasticsearchTransport elasticsearchTransport(
            RestClient restClient,
            JsonpMapper jsonpMapper,
            ObjectProvider<OpenTelemetry> openTelemetryProvider) {
        OpenTelemetry openTelemetry =
                openTelemetryProvider.getIfAvailable(OpenTelemetry::noop);
        return new RestClientTransport(
                restClient,
                jsonpMapper,
                null,
                new OpenTelemetryForElasticsearch(openTelemetry, false));
    }
}
