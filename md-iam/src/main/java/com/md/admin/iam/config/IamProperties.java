package com.md.admin.iam.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * md-iam 的非密钥类配置（密钥在 {@code md.iam.jwt}）。
 *
 * <pre>
 * md:
 *   iam:
 *     cors:
 *       allowed-origins: []          # 留空=不开 CORS
 *     login:
 *       max-failures: 5              # 同账号连续失败几次锁定
 *       lock-seconds: 600
 *       ip-max-per-minute: 20
 *     revocation:
 *       internal-token: ...          # 网关拉黑名单要带的共享密钥
 * </pre>
 */
@Data
@ConfigurationProperties(prefix = "md.iam")
public class IamProperties {

    private Cors cors = new Cors();

    private Login login = new Login();

    private Revocation revocation = new Revocation();

    /**
     * CORS。默认**不开**：门户与各平台同域（或走 vite 代理），跨域不是正常路径。
     * 真要放开必须显式列出来源，不用 {@code *} —— 带 Bearer 的接口放开通配来源
     * 等于把接口租给任何网页。
     */
    @Data
    public static class Cors {
        private List<String> allowedOrigins = new ArrayList<>();
    }

    /** 登录防爆破。内存实现，够单实例用；iam 多实例时要换成 Redis。 */
    @Data
    public static class Login {
        private int maxFailures = 5;
        private long lockSeconds = 600;
        private int ipMaxPerMinute = 20;
    }

    /**
     * 令牌作废信息的拉取（给网关用）。
     * 这是内网端点，仍要求一个共享密钥：否则任何能访问 iam 的人都能枚举出
     * "谁在什么时候注销过"，白送情报。
     */
    @Data
    public static class Revocation {
        private String internalToken = "";
    }
}
