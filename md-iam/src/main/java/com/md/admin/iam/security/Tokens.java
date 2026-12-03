package com.md.admin.iam.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 令牌的字节层工具：生成不透明刷新票 + 散列。
 *
 * <p>刷新票只在客户端出现一次，库里只留 SHA-256 —— 即使有人拿到库，也换不到票。
 * 访问票是 JWT（无状态、可离线验签），刷新票刻意做成有状态的随机串：
 * 只有这样才能"一次一换、发现重放、随时作废"，JWT 做不到这三件事。
 */
public final class Tokens {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    private Tokens() {
    }

    /** 256 位随机数，base64url 无填充（43 字符）。 */
    public static String newOpaqueToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return ENCODER.encodeToString(bytes);
    }

    public static String sha256Hex(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            // SHA-256 是 JDK 必备算法，取不到只可能是被裁剪过的运行环境，属于启动期致命问题。
            throw new IllegalStateException("计算 SHA-256 失败", e);
        }
    }
}
