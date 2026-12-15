package com.md.agentplatform.server.agent;

import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.model.resource.entity.McpServerEntity;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 远端 MCP 的请求头与查询参数必须真正送到服务端，不能只在数据库里“看起来配了”。
 *
 * <p>AgentScope 2.1 的 {@code McpClientBuilder} 只在已经选定 HTTP transport 后接受
 * headers/queryParams；先设置它们会被静默忽略。这里用一个强制校验 Bearer 头的本地
 * Streamable HTTP MCP 桩守住调用顺序：顺序错了初始化返回 401，正确时能列出工具。
 */
class DbMcpClientFactoryRemoteHttpTest {

    @Test
    void sendsConfiguredHeadersAndQueryParamsAfterSelectingTransport() throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> rawQuery = new AtomicReference<>();
        AtomicReference<Throwable> serverFailure = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            try {
                handle(exchange, authorization, rawQuery);
            } catch (Throwable failure) {
                serverFailure.set(failure);
                exchange.close();
            }
        });
        server.start();

        DbMcpClientFactory factory = new DbMcpClientFactory();
        try {
            ControlPlaneStore store = mock(ControlPlaneStore.class);
            McpServerEntity row = new McpServerEntity();
            row.setServerName("stub-mcp");
            row.setDisplayName("Stub MCP");
            row.setTransport("streamable");
            row.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp");
            row.setHeaders(Map.of(
                    "Authorization", "Bearer test-token",
                    "X-Apifox-Api-Version", "2025-09-01"));
            row.setQueryParams(Map.of("tenant", "tenant-value"));
            row.setTimeoutMs(5_000L);
            row.setInitTimeoutMs(5_000L);
            row.setEnabled(true);
            when(store.findMcpServer("stub-mcp")).thenReturn(row);

            ReflectionTestUtils.setField(factory, "store", store);
            ReflectionTestUtils.setField(factory, "runtimeProperties", new PlatformRuntimeProperties());

            McpServerBinding binding;
            try {
                binding = factory.get("stub-mcp");
            } catch (Throwable failure) {
                if (serverFailure.get() != null) {
                    throw new AssertionError("本地 MCP 桩处理请求失败", serverFailure.get());
                }
                throw failure;
            }

            assertTrue(binding.toolNames().contains("stub_tool"));
            assertEquals("Bearer test-token", authorization.get());
            assertEquals("tenant=tenant-value", rawQuery.get());
            assertTrue(binding.client().isInitialized());
        } finally {
            factory.close();
            server.stop(0);
        }
    }

    private static void handle(HttpExchange exchange, AtomicReference<String> authorization,
                               AtomicReference<String> rawQuery) throws IOException {
        try (exchange) {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            rawQuery.set(exchange.getRequestURI().getRawQuery());
            if (!"Bearer test-token".equals(authorization.get())) {
                send(exchange, 401, "");
                return;
            }
            if (body.contains("\"method\":\"initialize\"")) {
                send(exchange, 200, """
                        {"jsonrpc":"2.0","id":%s,"result":{
                          "protocolVersion":"2025-11-25",
                          "capabilities":{"tools":{"listChanged":false}},
                          "serverInfo":{"name":"stub-mcp","version":"1.0.0"}
                        }}
                        """.formatted(requestId(body)));
                return;
            }
            if (body.contains("\"method\":\"tools/list\"")) {
                send(exchange, 200, """
                        {"jsonrpc":"2.0","id":%s,"result":{"tools":[{
                          "name":"stub_tool",
                          "description":"stub",
                          "inputSchema":{"type":"object","properties":{}}
                        }]}}
                        """.formatted(requestId(body)));
                return;
            }
            exchange.sendResponseHeaders(202, -1);
        }
    }

    private static String requestId(String body) {
        Matcher matcher = Pattern.compile("\"id\"\\s*:\\s*(\"(?:\\\\.|[^\"])*\"|-?\\d+)").matcher(body);
        if (!matcher.find()) {
            throw new IllegalArgumentException("JSON-RPC 请求缺少 id: " + body);
        }
        return matcher.group(1);
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, status == 204 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
    }
}
