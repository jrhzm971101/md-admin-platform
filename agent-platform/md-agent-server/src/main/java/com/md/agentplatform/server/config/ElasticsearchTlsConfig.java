package com.md.agentplatform.server.config;

import org.apache.http.conn.ssl.NoopHostnameVerifier;
import org.elasticsearch.client.RestClientBuilder;
import org.springframework.boot.autoconfigure.elasticsearch.ElasticsearchProperties;
import org.springframework.boot.autoconfigure.elasticsearch.RestClientBuilderCustomizer;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Elasticsearch NLB 证书适配。
 *
 * <p>当前 NLB 后面的 Elasticsearch 节点证书 SAN 只包含 node01/localhost/容器 IP，
 * 不包含 NLB 域名。这里仍通过指定的 SSL Bundle 校验证书链，只关闭主机名匹配；
 * 如果后续为 NLB 签发包含域名的证书，应删除此定制器恢复完整主机名校验。
 */
@Configuration
public class ElasticsearchTlsConfig {

    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    RestClientBuilderCustomizer elasticsearchNlbHostnameCustomizer(
            ElasticsearchProperties properties, SslBundles sslBundles) {
        String bundleName = properties.getRestclient().getSsl().getBundle();
        if (bundleName == null || bundleName.isBlank()) {
            return builder -> {
            };
        }
        SslBundle bundle = sslBundles.getBundle(bundleName);
        return builder -> builder.setHttpClientConfigCallback(httpClient ->
                httpClient
                        .setSSLContext(bundle.createSslContext())
                        .setSSLHostnameVerifier(NoopHostnameVerifier.INSTANCE));
    }
}
