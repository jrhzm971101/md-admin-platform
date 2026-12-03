package com.md.dataplatform.server.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 兜底异常映射的回归测试。
 *
 * <p>为什么值得单独一个测试类：404 / 405 曾经全部落到 {@code @ExceptionHandler(Exception.class)} 上，
 * 返回 500 —— "路径写错了"看起来像"服务端崩了"。这个错之所以一直没被发现，是因为当时
 * 上游鉴权先返回 401，请求根本走不到 MVC。把行为钉进测试，下次再被兜底吞掉就会直接飘红。
 *
 * <p>用 standalone MockMvc（不起容器、不连库）：这层只关心"异常 → 状态码 + 响应体"。
 */
class DataPlatformExceptionHandlerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders.standaloneSetup(new StubController())
                .setControllerAdvice(new DataPlatformExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter())
                .build();
    }

    @Test
    @DisplayName("未匹配到处理器：404 + 带 path 的响应体，而不是 500")
    void notFoundIs404() throws Exception {
        MvcResult result = mockMvc.perform(get("/stub/missing"))
                .andExpect(status().isNotFound())
                .andReturn();

        JsonNode body = bodyOf(result);
        assertThat(body.get("code").asInt()).isEqualTo(404);
        assertThat(body.get("message").asText()).startsWith("接口不存在");
        assertThat(body.get("path").asText()).isEqualTo("/stub/missing");
    }

    @Test
    @DisplayName("路径对、方法不对：405，而不是 500")
    void wrongMethodIs405() throws Exception {
        MvcResult result = mockMvc.perform(get("/stub/method"))
                .andExpect(status().isMethodNotAllowed())
                .andReturn();

        JsonNode body = bodyOf(result);
        assertThat(body.get("code").asInt()).isEqualTo(405);
        assertThat(body.get("message").asText()).contains("GET");
    }

    @Test
    @DisplayName("真正的未知异常：兜底仍然是 500（别把 404 的修法顺手放宽）")
    void unknownExceptionStays500() throws Exception {
        MvcResult result = mockMvc.perform(get("/stub/boom"))
                .andExpect(status().isInternalServerError())
                .andReturn();

        JsonNode body = bodyOf(result);
        assertThat(body.get("code").asInt()).isEqualTo(500);
    }

    private JsonNode bodyOf(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    /** 只用来制造框架异常的最小控制器：不碰任何服务与数据库。 */
    @RestController
    static class StubController {

        /** 复现"路径没匹配到处理器"：Spring 6.1+ 抛的就是这个，日志里那句 "No static resource xxx"。 */
        @GetMapping("/stub/missing")
        String missing() throws NoResourceFoundException {
            throw new NoResourceFoundException(HttpMethod.GET, "stub/missing");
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
    }
}
