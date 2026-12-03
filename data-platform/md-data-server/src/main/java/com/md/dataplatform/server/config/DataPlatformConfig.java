package com.md.dataplatform.server.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 数据平台配置装配入口。
 *
 * <p>鉴权（验 md-iam JWT、{@code @CurrentUser}）由 md-security-spring-boot-starter 自动装配。
 * 全局异常**不走** md-common-web 的 BaseGlobalExceptionHandler —— 它把所有业务异常都返回
 * HTTP 200，而前端只在 {@code !response.ok} 时才当失败，200 的失败响应会被当成成功。
 * 本平台用自己的 {@code DataPlatformExceptionHandler}，见该类的说明。
 *
 * <p>{@code @MapperScan} 显式指定 mapper 包，而不是给每个接口打 {@code @Mapper}：
 * 「哪些接口是 mapper」是这一层的约定，集中写在一处比散在几十个文件里好核对 ——
 * 漏打一个 {@code @Mapper} 的症状是启动时注入不到 bean，而那时候报的是
 * 「某个 service 缺少构造参数」，得顺着依赖倒推回来。
 */
@Configuration
@MapperScan("com.md.dataplatform.server.mapper")
@EnableConfigurationProperties(DataPlatformProperties.class)
public class DataPlatformConfig {
}
