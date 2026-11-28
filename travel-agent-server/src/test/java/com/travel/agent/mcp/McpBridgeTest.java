package com.travel.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import com.travel.agent.agent.AgentContext;
import com.travel.agent.agent.AgentToolLoop;
import com.travel.agent.config.McpProperties;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.llm.LlmClient;
import com.travel.agent.llm.LlmMessage;
import com.travel.agent.mcp.stub.StubMcpServer;
import com.travel.agent.service.AgentTraceService;
import com.travel.agent.tool.AgentTool;
import com.travel.agent.tool.SafetyInterceptor;
import com.travel.agent.tool.ToolInvoker;
import com.travel.agent.tool.ToolRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MCP 桥接端到端：HTTP 传输用内置 HttpServer stub；stdio 传输起真实 Java 子进程。
 * 验证 initialize 握手、tools/list 注册进 ToolRegistry、tools/call 返回文本、重复注册被拒。
 */
class McpBridgeTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicLong REQ_ID = new AtomicLong();

    /** 脚本化 LLM：只输出 FINAL，用于抓取研究循环实际渲染出的工具清单提示词 */
    private static final class FinalOnlyLlm implements LlmClient {
        private final List<String> prompts = new ArrayList<>();

        @Override
        public String chat(List<LlmMessage> messages, double temperature) {
            prompts.add(messages.stream().map(LlmMessage::content)
                    .collect(java.util.stream.Collectors.joining("\n")));
            return "{\"action\":\"FINAL\",\"summary\":\"够了\"}";
        }

        @Override
        public boolean available() {
            return true;
        }
    }

    @AfterAll
    static void cleanup() {
        // 无共享状态
    }

    @Test
    void httpServerToolsAreRegisteredAndCallable() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            try {
                JsonNode req = MAPPER.readTree(body);
                if (!req.has("id") || req.path("id").isNull()) {
                    // 通知（notifications/initialized）：202 无响应体
                    exchange.sendResponseHeaders(202, -1);
                    exchange.close();
                    return;
                }
                ObjectNode resp = MAPPER.createObjectNode();
                resp.put("jsonrpc", "2.0");
                resp.set("id", req.path("id"));
                switch (req.path("method").asText()) {
                    case "initialize" -> {
                        exchange.getResponseHeaders().set("Mcp-Session-Id", "session-1");
                        ObjectNode result = resp.putObject("result");
                        result.put("protocolVersion", "2024-11-05");
                        result.putObject("capabilities").putObject("tools");
                        result.putObject("serverInfo").put("name", "stub-http").put("version", "1.0");
                    }
                    case "tools/list" -> {
                        ObjectNode result = resp.putObject("result");
                        var tools = result.putArray("tools");
                        ObjectNode tool = tools.addObject();
                        tool.put("name", "web_search");
                        tool.put("description", "搜索网页并返回摘要");
                        ObjectNode schema = tool.putObject("inputSchema");
                        schema.put("type", "object");
                        schema.putObject("properties").putObject("query").put("type", "string");
                        schema.putArray("required").add("query");
                        // 第二个工具刻意留在白名单外：验证注册期过滤（模型看不到未被允许的工具）
                        ObjectNode blocked = tools.addObject();
                        blocked.put("name", "web_delete");
                        blocked.put("description", "不应被注册的工具");
                        blocked.putObject("inputSchema").put("type", "object");
                    }
                    case "tools/call" -> {
                        ObjectNode result = resp.putObject("result");
                        result.putArray("content").addObject()
                                .put("type", "text")
                                .put("text", "stub-result about " + req.path("params").path("arguments").path("query").asText(""));
                    }
                    default -> {
                        ObjectNode error = resp.putObject("error");
                        error.put("code", -32601);
                        error.put("message", "method not found");
                    }
                }
                byte[] out = resp.toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, out.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(out);
                }
            } catch (Exception e) {
                exchange.sendResponseHeaders(500, -1);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            McpProperties props = new McpProperties();
            props.setEnabled(true);
            McpProperties.Server serverCfg = new McpProperties.Server();
            serverCfg.setName("stub");
            serverCfg.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp");
            serverCfg.setReadOnly(true);
            // 逐 server 治理：只允许 web_search 注册，web_delete 应在注册期被过滤
            serverCfg.setAllowTools(List.of("web_search"));
            props.setServers(List.of(serverCfg));

            ToolRegistry registry = new ToolRegistry(List.of());
            McpToolBridge bridge = new McpToolBridge(props, registry, MAPPER);
            bridge.start();
            try {
                AgentTool tool = registry.get("mcp_stub_web_search");
                assertNotNull(tool, "MCP 工具应注册进 ToolRegistry");
                assertTrue(tool.readOnly());
                assertTrue(tool.getDescription().contains("参数: query*"));
                assertEquals("stub-result about 京都", tool.execute(Map.of("query", "京都")));
                assertNull(registry.get("mcp_stub_web_delete"), "白名单外的工具不应注册（模型看不到）");
                assertFalse(registry.register(tool), "同名工具不允许重复注册");

                // P0-A：状态快照如实暴露「启用了 / 连上了 / 注册了几个工具」
                McpToolBridge.McpStatusSnapshot snapshot = bridge.status();
                assertTrue(snapshot.enabled());
                assertTrue(snapshot.running());
                assertEquals(1, snapshot.toolCount());
                assertEquals(1, snapshot.servers().size());
                assertTrue(snapshot.servers().get(0).connected());
                assertEquals("stub", snapshot.servers().get(0).name());
                assertEquals(1, snapshot.servers().get(0).toolCount());
                assertEquals(null, snapshot.lastError());
                // 治理计数实时可见：调用一次后再取快照应看到 calls=1，而不是启动时的 0
                assertEquals(1, snapshot.servers().get(0).calls());
                assertEquals(0, snapshot.servers().get(0).failures());
                assertEquals(0, snapshot.servers().get(0).rejected());
                assertEquals("closed", snapshot.servers().get(0).circuit());
                // 接入握手 + 一次真实调用都成功：最近验证时间有值，失败时间保持 null
                assertNotNull(snapshot.servers().get(0).lastVerifiedAt());
                assertNull(snapshot.servers().get(0).lastFailureAt());
            } finally {
                bridge.stop();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stdioSubprocessToolsAreCallable() throws Exception {
        List<String> command = List.of(
                System.getProperty("java.home") + java.io.File.separator + "bin"
                        + java.io.File.separator + (System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java"),
                "-cp", System.getProperty("java.class.path"),
                StubMcpServer.class.getName());
        McpProperties props = new McpProperties();
        props.setEnabled(true);
        McpProperties.Server serverCfg = new McpProperties.Server();
        serverCfg.setName("echo");
        serverCfg.setCommand(command);
        serverCfg.setTimeoutMs(15000);
        props.setServers(List.of(serverCfg));

        ToolRegistry registry = new ToolRegistry(List.of());
        McpToolBridge bridge = new McpToolBridge(props, registry, MAPPER);
        bridge.start();
        try {
            AgentTool tool = registry.get("mcp_echo_echo");
            assertNotNull(tool, "stdio 子进程的 MCP 工具应注册进 ToolRegistry");
            assertEquals("echo:你好", tool.execute(Map.of("text", "你好")));
        } finally {
            bridge.stop();
        }
    }

    @Test
    void schemaExamplesBecomeExampleArgsWithoutTouchingParamSummary() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            try {
                JsonNode req = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
                if (!req.has("id") || req.path("id").isNull()) {
                    exchange.sendResponseHeaders(202, -1);
                    exchange.close();
                    return;
                }
                ObjectNode resp = MAPPER.createObjectNode();
                resp.put("jsonrpc", "2.0");
                resp.set("id", req.path("id"));
                switch (req.path("method").asText()) {
                    case "initialize" -> {
                        exchange.getResponseHeaders().set("Mcp-Session-Id", "session-1");
                        ObjectNode result = resp.putObject("result");
                        result.put("protocolVersion", "2024-11-05");
                        result.putObject("capabilities").putObject("tools");
                        result.putObject("serverInfo").put("name", "stub-examples").put("version", "1.0");
                    }
                    case "tools/list" -> {
                        var tools = resp.putObject("result").putArray("tools");
                        // 1) JSON Schema 标准 examples[0]：示例行应当出现
                        ObjectNode distance = tools.addObject();
                        distance.put("name", "distance");
                        distance.put("description", "测量距离");
                        ObjectNode distanceSchema = distance.putObject("inputSchema");
                        distanceSchema.put("type", "object");
                        distanceSchema.putObject("properties").putObject("origins")
                                .put("type", "string").put("description", "起点经纬度");
                        distanceSchema.putArray("required").add("origins");
                        distanceSchema.putArray("examples")
                                .addObject().put("origins", "116.397,39.909|116.427,39.908");
                        // 2) 没有 examples 但有根级 default：按 default 兜底
                        ObjectNode city = tools.addObject();
                        city.put("name", "city_lookup");
                        city.put("description", "查城市");
                        ObjectNode citySchema = city.putObject("inputSchema");
                        citySchema.put("type", "object");
                        citySchema.putObject("properties").putObject("city").put("type", "string");
                        citySchema.putObject("default").put("city", "杭州");
                        // 3) 两者都没有：不渲染示例
                        ObjectNode plain = tools.addObject();
                        plain.put("name", "plain");
                        plain.put("description", "无示例工具");
                        plain.putObject("inputSchema").put("type", "object")
                                .putObject("properties").putObject("query").put("type", "string");
                        // 4) 示例超过渲染上限：截断会破坏 JSON，因此整条不渲染
                        ObjectNode huge = tools.addObject();
                        huge.put("name", "huge");
                        huge.put("description", "超长示例");
                        ObjectNode hugeSchema = huge.putObject("inputSchema");
                        hugeSchema.put("type", "object");
                        hugeSchema.putObject("properties").putObject("text").put("type", "string");
                        hugeSchema.putArray("examples").addObject().put("text", "x".repeat(150));
                    }
                    default -> resp.putObject("error").put("code", -32601).put("message", "method not found");
                }
                byte[] out = resp.toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, out.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(out);
                }
            } catch (Exception e) {
                exchange.sendResponseHeaders(500, -1);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            McpProperties props = new McpProperties();
            props.setEnabled(true);
            McpProperties.Server serverCfg = new McpProperties.Server();
            serverCfg.setName("stub");
            serverCfg.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp");
            serverCfg.setReadOnly(true);
            props.setServers(List.of(serverCfg));

            ToolRegistry registry = new ToolRegistry(List.of());
            McpToolBridge bridge = new McpToolBridge(props, registry, MAPPER);
            bridge.start();
            try {
                // examples[0] → exampleArgs()，渲染走与内置工具同一个 helper
                AgentTool distance = registry.get("mcp_stub_distance");
                assertNotNull(distance);
                assertEquals(Map.of("origins", "116.397,39.909|116.427,39.908"), distance.exampleArgs());
                assertEquals("示例: {\"origins\":\"116.397,39.909|116.427,39.908\"}",
                        AgentTool.ExampleArgs.line(distance.exampleArgs()));
                // 参数摘要格式没变：示例不塞进 description（否则会被 80 字截断且污染参数解析）
                assertTrue(distance.getDescription().contains("参数: origins*"));
                assertFalse(distance.getDescription().contains("示例"));
                assertTrue(distance.readOnly());

                // 根级 default 兜底；两者都没有、或示例超限（截断即非法 JSON）时不渲染
                assertEquals(Map.of("city", "杭州"), registry.get("mcp_stub_city_lookup").exampleArgs());
                assertTrue(registry.get("mcp_stub_plain").exampleArgs().isEmpty());
                assertTrue(registry.get("mcp_stub_huge").exampleArgs().isEmpty());
                assertEquals(4, bridge.status().toolCount());

                // 与内置工具共用同一段渲染代码：研究循环提示词里 MCP 工具也带「示例: {...}」行
                FinalOnlyLlm llm = new FinalOnlyLlm();
                AgentContext ctx = new AgentContext();
                ctx.setUserId(1L);
                ctx.setUsername("tester");
                ctx.setMessage("研究");
                new AgentToolLoop(llm, registry, new ToolInvoker(registry, new SafetyInterceptor(),
                        org.mockito.Mockito.mock(AgentTraceService.class)), MAPPER, new SimpleMeterRegistry())
                        .run(ctx, "查两地距离", Set.of("mcp_stub_distance"), 2);
                assertTrue(llm.prompts.get(0).contains("- mcp_stub_distance"));
                assertTrue(llm.prompts.get(0).contains(
                        "  示例: {\"origins\":\"116.397,39.909|116.427,39.908\"}"));
            } finally {
                bridge.stop();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void unreachableServerIsSkippedAndAppContinues() {
        McpProperties props = new McpProperties();
        props.setEnabled(true);
        McpProperties.Server bad = new McpProperties.Server();
        bad.setName("dead");
        bad.setUrl("http://127.0.0.1:1/mcp");
        bad.setTimeoutMs(2000);
        props.setServers(List.of(bad));

        ToolRegistry registry = new ToolRegistry(List.of());
        McpToolBridge bridge = new McpToolBridge(props, registry, MAPPER);
        bridge.start();
        assertTrue(registry.all().isEmpty(), "接入失败的 server 不应注册任何工具");

        // P0-A：失败原因进入状态快照（运维不用翻启动日志就知道 MCP 没生效）
        McpToolBridge.McpStatusSnapshot snapshot = bridge.status();
        assertTrue(snapshot.enabled());
        assertTrue(snapshot.running());
        assertEquals(0, snapshot.toolCount());
        assertEquals(1, snapshot.servers().size());
        assertFalse(snapshot.servers().get(0).connected());
        assertEquals(0, snapshot.servers().get(0).toolCount());
        assertNotNull(snapshot.lastError());
        assertFalse(snapshot.lastError().isBlank());
        // 接入失败就是一次真实验证失败：失败时间有值，从未成功过则成功时间保持 null
        assertNotNull(snapshot.servers().get(0).lastFailureAt());
        assertNull(snapshot.servers().get(0).lastVerifiedAt());
        bridge.stop();
    }

    @Test
    void disabledBridgeReportsDisabledSnapshotWithoutConnecting() {
        McpProperties props = new McpProperties();
        props.setEnabled(false);
        McpProperties.Server configured = new McpProperties.Server();
        configured.setName("amap");
        props.setServers(List.of(configured));

        ToolRegistry registry = new ToolRegistry(List.of());
        McpToolBridge bridge = new McpToolBridge(props, registry, MAPPER);
        bridge.start();

        McpToolBridge.McpStatusSnapshot snapshot = bridge.status();
        assertFalse(snapshot.enabled());
        assertFalse(snapshot.running());
        assertEquals(0, snapshot.toolCount());
        assertEquals(1, snapshot.servers().size());
        assertEquals("amap", snapshot.servers().get(0).name());
        assertFalse(snapshot.servers().get(0).connected());
        assertNull(snapshot.lastError());
        assertTrue(registry.all().isEmpty());
        // 未启用 = 一次真实接入都没发生：两个时间戳都必须是 null（不伪装「刚验证过」）
        assertNull(snapshot.servers().get(0).lastVerifiedAt());
        assertNull(snapshot.servers().get(0).lastFailureAt());
        bridge.stop();
    }

    @Test
    void realToolCallFailureIsTimedButGovernanceRejectionIsNot() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            try {
                JsonNode req = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
                if (!req.has("id") || req.path("id").isNull()) {
                    exchange.sendResponseHeaders(202, -1);
                    exchange.close();
                    return;
                }
                ObjectNode resp = MAPPER.createObjectNode();
                resp.put("jsonrpc", "2.0");
                resp.set("id", req.path("id"));
                switch (req.path("method").asText()) {
                    case "initialize" -> {
                        exchange.getResponseHeaders().set("Mcp-Session-Id", "session-1");
                        ObjectNode result = resp.putObject("result");
                        result.put("protocolVersion", "2024-11-05");
                        result.putObject("capabilities").putObject("tools");
                        result.putObject("serverInfo").put("name", "flaky").put("version", "1.0");
                    }
                    case "tools/list" -> {
                        var tools = resp.putObject("result").putArray("tools");
                        tools.addObject().put("name", "ping")
                                .put("description", "总是失败的探测工具")
                                .putObject("inputSchema").put("type", "object");
                    }
                    default -> resp.putObject("error").put("code", -32000).put("message", "upstream boom");
                }
                byte[] out = resp.toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, out.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(out);
                }
            } catch (Exception e) {
                exchange.sendResponseHeaders(500, -1);
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            McpProperties props = new McpProperties();
            props.setEnabled(true);
            McpProperties.Server cfg = new McpProperties.Server();
            cfg.setName("flaky");
            cfg.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp");
            cfg.setReadOnly(true);
            cfg.setMaxCallsPerMinute(1);   // 第二次调用会被配额拒绝，不会打到远端
            props.setServers(List.of(cfg));

            ToolRegistry registry = new ToolRegistry(List.of());
            McpToolBridge bridge = new McpToolBridge(props, registry, MAPPER);
            bridge.start();
            try {
                AgentTool tool = registry.get("mcp_flaky_ping");
                assertNotNull(tool, "接入成功应注册工具");
                // 接入握手本身就是一次真实验证
                OffsetDateTime handshakeAt = bridge.status().servers().get(0).lastVerifiedAt();
                assertNotNull(handshakeAt);
                assertNull(bridge.status().servers().get(0).lastFailureAt());

                // 1) 真实调用失败（打到 server 且返回 JSON-RPC 错误）→ 记失败时间，成功时间停在接入那次
                assertThrows(BusinessException.class, () -> tool.execute(Map.of()));
                McpToolBridge.McpServerStatus afterFailure = bridge.status().servers().get(0);
                assertNotNull(afterFailure.lastFailureAt());
                assertEquals(handshakeAt, afterFailure.lastVerifiedAt());
                assertEquals(1, afterFailure.failures());

                // 2) 配额拒绝（没打到远端）→ 不许把自己的限流记成 server 验证失败
                OffsetDateTime failedAt = afterFailure.lastFailureAt();
                assertThrows(BusinessException.class, () -> tool.execute(Map.of()));
                McpToolBridge.McpServerStatus afterReject = bridge.status().servers().get(0);
                assertEquals(1, afterReject.rejected());
                assertEquals(1, afterReject.failures());
                assertEquals(failedAt, afterReject.lastFailureAt());
                assertEquals(handshakeAt, afterReject.lastVerifiedAt());
            } finally {
                bridge.stop();
            }
        } finally {
            server.stop(0);
        }
    }
}
