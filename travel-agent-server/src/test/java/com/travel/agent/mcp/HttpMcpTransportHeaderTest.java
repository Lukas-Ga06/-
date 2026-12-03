package com.travel.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自定义 Header 注入的传输层契约：托管型 MCP 服务（如 ModelScope 的 12306 镜像）靠一个
 * Authorization Header 鉴权，注入错一次就是 401 且很难定位，因此把「发在哪几个请求上、
 * 会不会被协议 Header 挤掉、空值发不发、并发会不会串用」全部钉成测试。
 *
 * <p>用 JDK 内置 HttpServer 做 stub（与 {@link McpBridgeTest} 一致），不触网（R6）。
 */
class HttpMcpTransportHeaderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("自定义 Header 每次往返都携带：initialize、initialized 通知、tools/list")
    void customHeadersAreSentOnEveryRoundTrip() throws Exception {
        try (CaptureServer capture = new CaptureServer()) {
            HttpMcpTransport transport = new HttpMcpTransport(capture.url(), 5_000,
                    Map.of("Authorization", "Bearer test-token"));
            McpConnection connection = new McpConnection(transport, MAPPER);
            try {
                connection.initialize("travel-agent-test", "0.0.0");
                assertEquals(1, connection.listTools().size());
            } finally {
                connection.close();
            }

            List<Map<String, String>> requests = capture.requests();
            assertEquals(3, requests.size(), "initialize + notifications/initialized + tools/list");
            for (Map<String, String> seen : requests) {
                assertEquals("Bearer test-token", seen.get("authorization"),
                        seen.get("method") + " 应携带鉴权 Header");
                assertTrue(seen.get("contentType").startsWith("application/json"),
                        "协议 Content-Type 不能被自定义 Header 影响");
                assertTrue(seen.get("accept").contains("text/event-stream"),
                        "协议 Accept 不能被自定义 Header 影响");
            }
            assertEquals("", requests.get(0).get("session"), "握手前没有会话号");
            assertEquals("session-1", requests.get(1).get("session"), "initialize 之后的通知要带会话");
            assertEquals("session-1", requests.get(2).get("session"), "tools/list 也要带会话");
        }
    }

    @Test
    @DisplayName("协议 Header 不允许被配置覆盖（大小写不敏感）")
    void protocolHeadersCannotBeOverridden() {
        for (String name : List.of("Content-Type", "content-type", "Accept", "ACCEPT", "Mcp-Session-Id", "mcp-session-id")) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> new HttpMcpTransport("http://127.0.0.1:1/mcp", 1_000, Map.of(name, "forged")),
                    name + " 应被拒绝");
            assertTrue(error.getMessage().contains("协议 Header"), error.getMessage());
        }
    }

    @Test
    @DisplayName("非法 Header 名与 CRLF 值被拒（Fail Loud，不静默丢鉴权）")
    void invalidHeaderNameOrValueIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new HttpMcpTransport("http://127.0.0.1:1/mcp", 1_000, Map.of("Bad Header", "x")));
        assertThrows(IllegalArgumentException.class,
                () -> new HttpMcpTransport("http://127.0.0.1:1/mcp", 1_000, Map.of("X-Trace", "a\r\nX-Injected: 1")));
        assertThrows(IllegalArgumentException.class,
                () -> new HttpMcpTransport("http://127.0.0.1:1/mcp", 1_000, Map.of("", "x")));
    }

    @Test
    @DisplayName("空值/空白值被丢弃：未配置 Token 时不发空的 Authorization")
    void blankHeaderValuesAreDropped() {
        assertTrue(HttpMcpTransport.normalizeHeaders(null).isEmpty());
        assertTrue(HttpMcpTransport.normalizeHeaders(Map.of()).isEmpty());
        assertTrue(HttpMcpTransport.normalizeHeaders(Map.of("Authorization", "", "X-Trace", "  ")).isEmpty());
        assertEquals(Map.of("Authorization", "Bearer t"),
                HttpMcpTransport.normalizeHeaders(Map.of("Authorization", "Bearer t", "X-Trace", "")));
    }

    @Test
    @DisplayName("并发请求：两个 server 的 Authorization 不串用")
    void concurrentTransportsDoNotLeakHeadersAcrossServers() throws Exception {
        try (CaptureServer alpha = new CaptureServer(); CaptureServer beta = new CaptureServer()) {
            McpConnection alphaConnection = new McpConnection(
                    new HttpMcpTransport(alpha.url(), 5_000, Map.of("Authorization", "Bearer token-a")), MAPPER);
            McpConnection betaConnection = new McpConnection(
                    new HttpMcpTransport(beta.url(), 5_000, Map.of("Authorization", "Bearer token-b")), MAPPER);
            try {
                alphaConnection.initialize("travel-agent-test", "0.0.0");
                betaConnection.initialize("travel-agent-test", "0.0.0");

                ExecutorService pool = Executors.newFixedThreadPool(8);
                try {
                    CountDownLatch start = new CountDownLatch(1);
                    List<Future<?>> futures = new ArrayList<>();
                    for (int i = 0; i < 10; i++) {
                        futures.add(pool.submit(invocation(alphaConnection, start)));
                        futures.add(pool.submit(invocation(betaConnection, start)));
                    }
                    start.countDown();
                    for (Future<?> future : futures) {
                        future.get(15, TimeUnit.SECONDS);
                    }
                } finally {
                    pool.shutdownNow();
                }

                assertFalse(alpha.requests().isEmpty());
                assertFalse(beta.requests().isEmpty());
                assertTrue(alpha.requests().stream()
                        .allMatch(seen -> "Bearer token-a".equals(seen.get("authorization"))));
                assertTrue(beta.requests().stream()
                        .allMatch(seen -> "Bearer token-b".equals(seen.get("authorization"))));
                assertTrue(alpha.requests().stream().noneMatch(seen -> "Bearer token-b".equals(seen.get("authorization"))));
                assertTrue(beta.requests().stream().noneMatch(seen -> "Bearer token-a".equals(seen.get("authorization"))));
            } finally {
                alphaConnection.close();
                betaConnection.close();
            }
        }
    }

    private static Callable<Void> invocation(McpConnection connection, CountDownLatch start) {
        return () -> {
            start.await();
            connection.listTools();
            return null;
        };
    }

    /** 记录每个请求的 method 与关心的 Header；响应覆盖 initialize / tools/list / tools/call。 */
    private static final class CaptureServer implements AutoCloseable {

        private final HttpServer server;
        private final ConcurrentLinkedQueue<Map<String, String>> requests = new ConcurrentLinkedQueue<>();

        CaptureServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/mcp", this::handle);
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
        }

        List<Map<String, String>> requests() {
            return List.copyOf(requests);
        }

        private void handle(HttpExchange exchange) throws IOException {
            try {
                JsonNode request = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
                Map<String, String> seen = new LinkedHashMap<>();
                seen.put("method", request.path("method").asText(""));
                seen.put("authorization", header(exchange, "Authorization"));
                seen.put("session", header(exchange, "Mcp-Session-Id"));
                seen.put("contentType", header(exchange, "Content-Type"));
                seen.put("accept", header(exchange, "Accept"));
                requests.add(seen);

                if (!request.has("id") || request.path("id").isNull()) {
                    exchange.sendResponseHeaders(202, -1);
                    return;
                }

                ObjectNode response = MAPPER.createObjectNode();
                response.put("jsonrpc", "2.0");
                response.set("id", request.path("id"));
                switch (request.path("method").asText()) {
                    case "initialize" -> {
                        exchange.getResponseHeaders().set("Mcp-Session-Id", "session-1");
                        ObjectNode result = response.putObject("result");
                        result.put("protocolVersion", "2024-11-05");
                        result.putObject("capabilities").putObject("tools");
                        result.putObject("serverInfo").put("name", "stub-header").put("version", "1.0");
                    }
                    case "tools/list" -> {
                        ObjectNode result = response.putObject("result");
                        ObjectNode tool = result.putArray("tools").addObject();
                        tool.put("name", "web_search");
                        tool.put("description", "stub");
                        tool.putObject("inputSchema").put("type", "object");
                    }
                    case "tools/call" -> response.putObject("result")
                            .putArray("content").addObject().put("type", "text").put("text", "ok");
                    default -> {
                        ObjectNode error = response.putObject("error");
                        error.put("code", -32601);
                        error.put("message", "method not found");
                    }
                }
                byte[] out = response.toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, out.length);
                try (OutputStream body = exchange.getResponseBody()) {
                    body.write(out);
                }
            } catch (RuntimeException e) {
                exchange.sendResponseHeaders(500, -1);
            } finally {
                exchange.close();
            }
        }

        private static String header(HttpExchange exchange, String name) {
            String value = exchange.getRequestHeaders().getFirst(name);
            return value == null ? "" : value.trim();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}