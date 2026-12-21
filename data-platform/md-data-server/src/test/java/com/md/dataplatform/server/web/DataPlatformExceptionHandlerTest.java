package com.md.dataplatform.server.web;

import com.md.dataplatform.server.client.MagicPayloadException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.resource.NoResourceFoundException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 兜底异常映射的回归测试。
 *
 * <p>为什么值得单独一个测试类：404 / 405 曾经全部落到 {@code @ExceptionHandler(Exception.class)} 上，
 * 返回 500 —— "路径写错了"看起来像"服务端崩了"。这个错之所以一直没被发现，是因为当时
 * 上游鉴权先返回 401，请求根本走不到控制器。把行为钉进测试，下次再被兜底吞掉就会直接飘红。
 *
 * <p>用 standalone WebTestClient（不起容器、不连库）：这层只关心"异常 → 状态码 + 响应体"。
 */
class DataPlatformExceptionHandlerTest {

    private WebTestClient client;

    @BeforeEach
    void setUp() {
        this.client = WebTestClient.bindToController(new StubController())
                .controllerAdvice(new DataPlatformExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("未匹配到处理器：404 + 带 path 的响应体，而不是 500")
    void notFoundIs404() throws Exception {
        client.get().uri("/stub/missing").exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo(404)
                .jsonPath("$.message").value(message ->
                        assertThat(String.valueOf(message)).startsWith("接口不存在"))
                .jsonPath("$.path").isEqualTo("/stub/missing");
    }

    @Test
    @DisplayName("路径对、方法不对：405，而不是 500")
    void wrongMethodIs405() throws Exception {
        client.get().uri("/stub/method").exchange()
                .expectStatus().isEqualTo(405)
                .expectBody()
                .jsonPath("$.code").isEqualTo(405)
                .jsonPath("$.message").value(message ->
                        assertThat(String.valueOf(message)).contains("GET"));
    }

    @Test
    @DisplayName("真正的未知异常：兜底仍然是 500（别把 404 的修法顺手放宽）")
    void unknownExceptionStays500() throws Exception {
        client.get().uri("/stub/boom").exchange()
                .expectStatus().is5xxServerError()
                .expectBody()
                .jsonPath("$.code").isEqualTo(500)
                .jsonPath("$.message").value(message -> {
                    assertThat(String.valueOf(message))
                            .startsWith("服务暂时不可用，请稍后重试（错误编号：");
                    assertThat(String.valueOf(message)).doesNotContain("连接池炸了");
                });
    }

    @Test
    void upstreamPayloadFailureIsSpecific502() {
        client.get().uri("/stub/upstream").exchange()
                .expectStatus().isEqualTo(502)
                .expectBody()
                .jsonPath("$.code").isEqualTo(502)
                .jsonPath("$.message").value(message ->
                        assertThat(String.valueOf(message)).contains("缺少字段 metricCode"));
    }

    @Test
    void accessDeniedIs403() {
        client.get().uri("/stub/denied").exchange()
                .expectStatus().isForbidden()
                .expectBody()
                .jsonPath("$.code").isEqualTo(403)
                .jsonPath("$.message").isEqualTo("无权限执行该操作");
    }

    /** 只用来制造框架异常的最小控制器：不碰任何服务与数据库。 */
    @RestController
    static class StubController {

        /** 复现"路径没匹配到处理器"：Spring 6.1+ 抛的就是这个，日志里那句 "No static resource xxx"。 */
        @GetMapping("/stub/missing")
        String missing() {
            throw new NoResourceFoundException("stub/missing");
        }

        /** 复现"路径对、方法不对"：这里只映射 POST，测试用 GET 打它。 */
        @PostMapping("/stub/method")
        String onlyPost() {
            return "ok";
        }

        /** 复现"真的出事了"：必须仍然走兜底 500。 */
        @GetMapping("/stub/boom")
        String boom() {
            throw new IllegalStateException("连接池炸了");
        }

        @GetMapping("/stub/upstream")
        String upstream() {
            throw new MagicPayloadException("缺少字段 metricCode");
        }

        @GetMapping("/stub/denied")
        String denied() {
            throw new AccessDeniedException("denied");
        }
    }
}
