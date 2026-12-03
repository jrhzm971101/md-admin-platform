package com.md.admin.common.core.exception;

import com.md.admin.common.core.api.ResultCode;

/** 业务异常，由各服务统一捕获并转成 {@code R}。 */
public class BizException extends RuntimeException {

    private final int code;

    public BizException(String message) {
        this(ResultCode.BIZ_ERROR.code(), message);
    }

    public BizException(int code, String message) {
        super(message);
        this.code = code;
    }

    public BizException(ResultCode rc) {
        super(rc.msg());
        this.code = rc.code();
    }

    public int getCode() {
        return code;
    }
}
