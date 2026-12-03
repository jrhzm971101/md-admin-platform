package com.md.admin.iam.config;

import com.md.admin.iam.service.UserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 引导首个 SUPER_ADMIN：仅当 platform_user 为空且配置了 MD_IAM_BOOTSTRAP_ADMIN 时创建。
 * DB 不可达时不阻断启动，仅告警。
 */
@Component
public class BootstrapAdminSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminSeeder.class);

    private final UserService userService;
    private final PasswordEncoder passwordEncoder;

    @Value("${MD_IAM_BOOTSTRAP_ADMIN:admin}")
    private String adminUsername;

    @Value("${MD_IAM_BOOTSTRAP_PASSWORD:admin123}")
    private String adminPassword;

    public BootstrapAdminSeeder(UserService userService, PasswordEncoder passwordEncoder) {
        this.userService = userService;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            if (!userService.listUsers().isEmpty()) {
                return;
            }
            userService.create(adminUsername, passwordEncoder.encode(adminPassword),
                    adminUsername, "SUPER_ADMIN");
            log.warn("[Bootstrap] 已创建引导超管 {}，请立即登录修改口令", adminUsername);
        } catch (Exception e) {
            log.warn("[Bootstrap] 引导超管创建跳过（DB 不可达?）: {}", e.getMessage());
        }
    }
}
