package com.md.agentplatform.server.config;

import org.apache.http.auth.AuthScope;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.apache.http.conn.ssl.NoopHostnameVerifier;
import org.apache.http.impl.client.BasicCredentialsProvider;
import org.elasticsearch.client.RestClientBuilder;
import org.springframework.boot.autoconfigure.elasticsearch.ElasticsearchProperties;
import org.springframework.boot.autoconfigure.elasticsearch.RestClientBuilderCustomizer;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import java.util.concurrent.TimeUnit;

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
        /*
         * setHttpClientConfigCallback 会替换 Spring Boot 默认 callback，而不是叠加。
         * 默认 callback 里同时装着 ES 用户名/密码，因此这里必须显式补回
         * BasicCredentialsProvider；否则 TLS 可以成功，但每个请求都会报
         * security_exception: missing authentication credentials。
         */
        boolean hasCredentials = properties.getUsername() != null
                && !properties.getUsername().isBlank()
                && properties.getPassword() != null
                && !properties.getPassword().isBlank();
        return builder -> builder.setHttpClientConfigCallback(httpClient -> {
            if (hasCredentials) {
                BasicCredentialsProvider credentials = new BasicCredentialsProvider();
                credentials.setCredentials(
                        AuthScope.ANY,
                        new UsernamePasswordCredentials(
                                properties.getUsername(), properties.getPassword()));
                httpClient.setDefaultCredentialsProvider(credentials);
            }
            return httpClient
                    .setSSLContext(bundle.createSslContext())
                    .setSSLHostnameVerifier(NoopHostnameVerifier.INSTANCE)
                    /*
                     * 公网 NLB 会回收空闲连接。池中连接存活时间必须短于中间设备空闲超时，
                     * 否则下一次搜索会复用已被回收的连接并收到 Connection reset。
                     */
                    .setConnectionTimeToLive(30, TimeUnit.SECONDS);
        });
    }
}
