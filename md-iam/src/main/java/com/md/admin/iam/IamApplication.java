package com.md.admin.iam;

import com.md.admin.iam.config.IamProperties;
import com.md.admin.iam.security.JwtProperties;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@MapperScan("com.md.admin.iam.mapper")
// 定时任务用于两件事：清理过期刷新票/黑名单行、清理登录限流的内存计数。
@EnableScheduling
@EnableConfigurationProperties({JwtProperties.class, IamProperties.class})
public class IamApplication {

    public static void main(String[] args) {
        SpringApplication.run(IamApplication.class, args);
    }
}
