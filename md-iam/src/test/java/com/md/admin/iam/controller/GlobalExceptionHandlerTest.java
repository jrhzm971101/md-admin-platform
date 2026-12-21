package com.md.admin.iam.controller;

import com.md.admin.common.core.api.R;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void illegalArgumentKeepsSpecificReason() {
        ResponseEntity<R<Void>> response =
                handler.badArgument(new IllegalArgumentException("用户名格式不正确"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().msg()).isEqualTo("用户名格式不正确");
    }

    @Test
    void accessDeniedIs403() {
        ResponseEntity<R<Void>> response =
                handler.accessDenied(new AccessDeniedException("denied"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().code()).isEqualTo(403);
        assertThat(response.getBody().msg()).isEqualTo("无权限执行该操作");
    }

    @Test
    void unknownExceptionUsesGenericMessageWithoutLeakingCause() {
        ResponseEntity<R<Void>> response =
                handler.unknown(new IllegalStateException("数据库连接池已耗尽"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody().msg())
                .startsWith("服务暂时不可用，请稍后重试（错误编号：")
                .doesNotContain("数据库连接池已耗尽");
    }
}
