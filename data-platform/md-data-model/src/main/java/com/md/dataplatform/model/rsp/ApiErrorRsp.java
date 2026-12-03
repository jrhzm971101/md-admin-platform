package com.md.dataplatform.model.rsp;

/**
 * 平台统一的错误响应体。
 *
 * <p>字段名取 message 而不是 msg：前端 lib/apiClient.ts 的 readApiError 按
 * error / message 取值，用 msg 会让所有错误在页面上退化成「请求失败 (500)」，
 * 排查时看不到任何线索。因此这里刻意不复用 md-common-core 的 R
 * （它用 msg，且把所有业务异常都返回 200）。
 *
 * @param code    业务码，与 HTTP 状态码保持一致
 * @param message 人可读的原因说明
 * @param path    出错的请求路径，便于对着日志定位
 */
public record ApiErrorRsp(int code, String message, String path) {
}
