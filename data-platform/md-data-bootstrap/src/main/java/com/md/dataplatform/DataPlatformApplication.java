package com.md.dataplatform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Md-Data-Platform 入口。
 *
 * <p>依赖方向：bootstrap → server → model，单向无倒置。控制器、领域服务与平台基础设施均位于
 * server 模块，本模块只负责启动与运行配置。
 */
@SpringBootApplication
public class DataPlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(DataPlatformApplication.class, args);
    }
}
