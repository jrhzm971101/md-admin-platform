package com.md.agentplatform.server.config;

import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;

/**
 * 主库（业务库 {@code md-agent-platform}）连接池。
 *
 * <h2>为什么显式声明</h2>
 * 项目里可能同时出现主库、Skill 仓库和框架状态库等 DataSource。显式声明主库并标
 * {@code @Primary}，让 Mapper、控制面仓库和 AgentStateStore 的默认按类型注入都稳定命中业务库。
 * 工作区文件已经不再使用 MySQL KV，这个类也不再承担区分工作区连接池的职责。
 *
 * <h2>为什么用 DataSourceProperties 而不是把 spring.datasource.* 再抄一遍</h2>
 * {@code initializeDataSourceBuilder()} 就是 Spring Boot 自己绑定 url / username /
 * password / driver-class-name 的入口，连 {@code spring.datasource.type} 这种"换池实现"的
 * 开关也一并继承。手抄一遍等于把 Boot 的绑定规则复制了一份，它以后多一个键，我们这份就悄悄落后。
 *
 * <p>一处已知的能力损失：{@code spring.datasource.hikari.*} 这类池级细调由 Boot 的
 * {@code DataSourceConfiguration.Hikari} 用 {@code @ConfigurationProperties} 直接绑到池上，
 * 而那条自动配置现在已经退出，所以本项目暂时没有池级细调入口（实测 yml 里也没用到）。
 * 真需要时在这里补一个 {@code @ConfigurationProperties("spring.datasource.hikari")} 的
 * {@code HikariConfig} 即可 —— 那样会同时把池实现锁死成 Hikari，所以不是默认选择。
 */
@Configuration
public class DataSourceConfig {

    /**
     * 主库连接参数。
     *
     * <p>bean 名保持 {@code dataSourceProperties}，与 Boot 的默认命名习惯一致 ——
     * 将来若有自动配置按名字找它，不会找不到。
     */
    @Bean
    @Primary
    @ConfigurationProperties("spring.datasource")
    public DataSourceProperties dataSourceProperties() {
        return new DataSourceProperties();
    }

    /**
     * 业务库连接池。
     *
     * <p>{@code @Primary} 让默认按类型注入稳定命中业务库。
     */
    @Bean("dataSource")
    @Primary
    public DataSource dataSource(DataSourceProperties dataSourceProperties) {
        return dataSourceProperties.initializeDataSourceBuilder().build();
    }
}
