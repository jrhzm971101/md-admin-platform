package com.md.admin.iam.security;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

/**
 * JWT 签发配置。私钥留空时每次启动生成随机 RSA 密钥（仅骨架/本地用）；
 * 生产将 {@code md.iam.jwt.private-key} 配成 PKCS#8 PEM（存 Nacos/env）。
 */
@Data
@ConfigurationProperties(prefix = "md.iam.jwt")
public class JwtProperties {

    private String issuer = "http://localhost:9090";

    /**
     * 签名密钥标识（JWT header 的 kid）。
     * 默认**留空**=由公钥指纹派生：换密钥自动换 kid。
     * 写死成 "md-iam-1" 的坏处很隐蔽 —— 换了密钥以后下游缓存的 JWKS 里
     * 同一个 kid 指向两把不同的钥匙，验签失败且看不出原因。
     */
    private String keyId = "";

    /** 可选：PKCS#8 PEM 私钥文本；为空则随机生成。 */
    private String privateKey;

    /**
     * 可选：私钥落盘路径。没配 private-key 时用它保证"重启不换密钥"。
     * 文件不存在则首次启动生成并写入，之后每次启动读同一份。
     */
    private String keyStoreFile = Path.of(
            System.getProperty("user.home"), ".md-admin-platform", "iam", "md-iam-jwt.pem").toString();

    /**
     * 访问票有效期（秒）。
     * 默认 1800（30 分钟）而不是 12 小时：访问票是无状态的，签发出去就只能等它自己过期，
     * "登出后立刻在所有平台失效"要靠网关拉黑名单实现；TTL 越短，这条兜底路径的窗口越小。
     * 用户不会因此频繁重登 —— 到期前由刷新票静默续期。
     */
    private long ttlSeconds = 1800;

    /** 刷新票有效期（秒），默认 7 天。 */
    private long refreshTtlSeconds = 604800;

    /**
     * 刷新票重放宽限窗口（秒），默认 60。
     *
     * <p>轮换时旧票会立刻作废。弱网下"刷新请求成功但响应丢了、客户端拿旧票重试"很常见，
     * 若不设宽限，这种良性重试会被判成重放并把该用户整条票链作废（等于全端被踢下线）。
     * 窗口内只回 401 让它重新登录，不动链条；超出窗口才按重放处理。
     */
    private long refreshReuseGraceSeconds = 60;
}
