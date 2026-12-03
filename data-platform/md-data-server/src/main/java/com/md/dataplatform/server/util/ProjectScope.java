package com.md.dataplatform.server.util;

/**
 * 站点作用域解析。
 *
 * <p>站点同时可能出现在三处：请求头 X-Project、查询参数 ?project=、请求体 project 字段。
 * 三者不一致时必须**直接拒绝**，不能"以某一个为准"：
 * 跨站点写数据是本领域最严重的错误（Ghana 的指标写进 Uganda 的字典，
 * 之后告警会拿 Uganda 的阈值去评估 Ghana 的值，而且两边都"看起来有数据"）。
 */
public final class ProjectScope {

    private ProjectScope() {
    }

    /**
     * 合并两个来源的站点标识。
     *
     * @param bodyProject   请求体 / 查询参数里的站点，可为空
     * @param headerProject 请求头 X-Project，可为空
     * @return 唯一的站点标识
     * @throws IllegalArgumentException 两处都为空，或两处非空但不一致
     */
    public static String resolve(String bodyProject, String headerProject) {
        String body = trimToNull(bodyProject);
        String header = trimToNull(headerProject);
        if (body == null && header == null) {
            return null;
        }
        if (body == null) {
            return header;
        }
        if (header == null) {
            return body;
        }
        if (!body.equals(header)) {
            throw new IllegalArgumentException("站点标识不一致：请求体为 " + body
                    + "，请求头 X-Project 为 " + header + "。跨站点操作已被拒绝。");
        }
        return body;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
