package com.md.admin.common.core.api;

/** 统一响应包装。 */
public record R<T>(int code, String msg, T data) {

    public static <T> R<T> ok(T data) {
        return new R<>(ResultCode.OK.code(), ResultCode.OK.msg(), data);
    }

    public static R<Void> ok() {
        return ok(null);
    }

    public static <T> R<T> fail(ResultCode rc) {
        return new R<>(rc.code(), rc.msg(), null);
    }

    public static <T> R<T> fail(int code, String msg) {
        return new R<>(code, msg, null);
    }

    public boolean success() {
        return code == ResultCode.OK.code();
    }
}
