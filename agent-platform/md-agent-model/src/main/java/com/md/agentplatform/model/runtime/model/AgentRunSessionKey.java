package com.md.agentplatform.model.runtime.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 平台会话键的稳定摘要。
 *
 * <p>执行表用 {@code (agentName, userId, sessionId)} 识别一个会话，但数据库不能靠
 * “活跃时唯一、结束后不唯一”的复合索引表达这个约束。因此把三者压成固定长度的
 * {@code active_session_key}：活跃行写摘要，终态行写 {@code NULL}；
 * MySQL 唯一索引允许多个 {@code NULL}，于是同一个会话结束多次也可以留下历史。
 *
 * <p>摘要输入采用“长度 + 内容”的分段编码，避免简单拼接造成歧义，例如
 * {@code ("ab", "c")} 与 {@code ("a", "bc")} 不能得到同一输入。
 */
public final class AgentRunSessionKey {

    private AgentRunSessionKey() {
    }

    public static String hash(String agentName, String userId, String sessionId) {
        String material = segment(agentName, "agentName")
                + segment(userId, "userId")
                + segment(sessionId, "sessionId");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不支持 SHA-256", e);
        }
    }

    private static String segment(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
        String normalized = value.trim();
        return normalized.length() + ":" + normalized + "|";
    }
}
