package com.md.dataplatform.server.web;

import com.md.admin.common.core.exception.BizException;
import com.md.dataplatform.model.rsp.ApiErrorRsp;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * data-platform 全局异常处理。
 *
 * <p>为什么不用 md-common-web 的 BaseGlobalExceptionHandler：它把所有业务异常都返回
 * HTTP 200 + R{code,msg,data}，而前端 apiClient 的 apiResponse 只在 !response.ok 时抛错 ——
 * 200 的失败响应会被当成成功，页面拿到一个 data 为 null 的「成功结果」，比直接报错难查得多。
 * 因此这里刻意使用真实的状态码，并把原因放在 message 字段（readApiError 认这个字段）。
 *
 * <p>成功响应不受影响：R 包装的接口（/data/ping、/data/metric-sync）与裸 JSON 接口
 * （/api/indicators）都原样返回，只有出错时才走到这里。
 */
@RestControllerAdvice
public class DataPlatformExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(DataPlatformExceptionHandler.class);

    /** 业务异常。BizException 的 code 就是期望的 HTTP 状态码；不在已知范围时按 400 处理。 */
    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiErrorRsp> handleBiz(BizException e, HttpServletRequest request) {
        int code = e.getCode();
        HttpStatus status = switch (code) {
            case 400, 401, 403, 404, 405, 409, 429 -> HttpStatus.valueOf(code);
            case 500 -> HttpStatus.INTERNAL_SERVER_ERROR;
            default -> HttpStatus.BAD_REQUEST;
        };
        if (status.is5xxServerError()) {
            logger.error("业务异常被判为服务端错误: code={}, msg={}", code, e.getMessage(), e);
        } else {
            logger.warn("业务异常: code={}, msg={}, path={}", code, e.getMessage(), request.getRequestURI());
        }
        return ResponseEntity.status(status)
                .body(new ApiErrorRsp(status.value(), e.getMessage(), request.getRequestURI()));
    }

    /**
     * 站点标识在请求头/参数/请求体之间不一致（ProjectScope 抛出的就是这一类）。
     *
     * <p>单独处理而不是并进下面的兜底：这类错误必须让人一眼看出「是站点写串了」，
     * 不能混进「请求格式不正确」里。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiErrorRsp> handleBadArgument(IllegalArgumentException e,
                                                         HttpServletRequest request) {
        logger.warn("参数错误: {}, path={}", e.getMessage(), request.getRequestURI());
        return badRequest(e.getMessage(), request);
    }

    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            MissingRequestHeaderException.class,
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<ApiErrorRsp> handleMalformedRequest(Exception e, HttpServletRequest request) {
        logger.warn("请求格式错误: {}, path={}", e.getMessage(), request.getRequestURI());
        return badRequest("请求格式不正确：" + e.getMessage(), request);
    }

    /**
     * 路径没有对应的处理器或静态资源。Spring 6.1+ 对未匹配路径抛的是 {@code NoResourceFoundException}，
     * 它下面那行 "No static resource xxx" 的日志就是这么来的。
     *
     * <p>必须单独接住：末尾的 {@code @ExceptionHandler(Exception.class)} 兜底会把它当成"未处理异常"
     * 返回 500 —— 于是"路径写错了"看起来像"服务端崩了"（实测 {@code /ping}、{@code /api/accounts} 都是 500）。
     *
     * <p>只记 debug：这类请求大多是扫描器或手抖，记 ERROR 会把真问题淹掉；
     * 状态码加上响应体里的 path 已经够定位了。
     */
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ApiErrorRsp> handleNotFound(Exception e, HttpServletRequest request) {
        logger.debug("接口不存在: {}, path={}", e.getMessage(), request.getRequestURI());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiErrorRsp(HttpStatus.NOT_FOUND.value(),
                        "接口不存在：" + request.getRequestURI(), request.getRequestURI()));
    }

    /**
     * 路径对、方法不对（例如对 {@code /api/indicators/{id}} 打 PATCH）。
     * 与 404 同一个根因：不单独接住就会被兜底吞成 500。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiErrorRsp> handleMethodNotSupported(HttpRequestMethodNotSupportedException e,
                                                               HttpServletRequest request) {
        logger.warn("请求方法不支持: {}, path={}", e.getMessage(), request.getRequestURI());
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(new ApiErrorRsp(HttpStatus.METHOD_NOT_ALLOWED.value(),
                        "请求方法不支持：" + e.getMethod(), request.getRequestURI()));
    }

    /** 兜底：不认识的异常一律 500。404 / 405 已在上面单独接住，不会落到这里。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorRsp> handleUnknown(Exception e, HttpServletRequest request) {
        logger.error("未处理异常, path={}", request.getRequestURI(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ApiErrorRsp(HttpStatus.INTERNAL_SERVER_ERROR.value(),
                        "系统异常，请查看服务端日志", request.getRequestURI()));
    }

    private static ResponseEntity<ApiErrorRsp> badRequest(String message, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiErrorRsp(HttpStatus.BAD_REQUEST.value(), message, request.getRequestURI()));
    }
}
