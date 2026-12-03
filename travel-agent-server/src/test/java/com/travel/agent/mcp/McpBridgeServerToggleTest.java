package com.travel.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.travel.agent.config.McpProperties;
import com.travel.agent.tool.ToolRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * per-server 开关的接线契约：{@code enabled=false} 的 server 应当完全不接触外部，
 * 也不能在状态快照里冒充「接入失败的 server」；开了开关却没配传输参数则必须按该 server 的
 * 接入失败上报（Fail Loud），而不是静默跳过。
 */
class McpBridgeServerToggleTest {

    @Test
    @DisplayName("enabled=false：不发起任何连接、不注册工具、不进状态快照")
    void disabledServerIsNeverContacted() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/mcp", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        stub.start();
        try {
            McpProperties properties = new McpProperties();
            properties.setEnabled(true);
            McpProperties.Server disabled = new McpProperties.Server();
            disabled.setName("train12306");
            disabled.setUrl("http://127.0.0.1:" + stub.getAddress().getPort() + "/mcp");
            disabled.setEnabled(false);
            properties.setServers(List.of(disabled));

            ToolRegistry registry = new ToolRegistry(List.of());
            McpToolBridge bridge = new McpToolBridge(properties, registry, new ObjectMapper());
            bridge.start();
            try {
                assertEquals(0, hits.get(), "禁用的 server 不应被探测一次");
                assertTrue(bridge.status().servers().isEmpty(), "禁用的 server 不是「接入失败」，不应出现在状态快照里");
                assertEquals(0, bridge.status().toolCount());
            } finally {
                bridge.stop();
            }
        } finally {
            stub.stop(0);
        }
    }

    @Test
    @DisplayName("enabled 但 url/command 都没配：按该 server 的接入失败上报")
    void missingTransportConfigIsReportedPerServer() {
        McpProperties properties = new McpProperties();
        properties.setEnabled(true);
        McpProperties.Server broken = new McpProperties.Server();
        broken.setName("train12306");
        properties.setServers(List.of(broken));

        ToolRegistry registry = new ToolRegistry(List.of());
        McpToolBridge bridge = new McpToolBridge(properties, registry, new ObjectMapper());
        bridge.start();
        try {
            McpToolBridge.McpServerStatus row = bridge.status().servers().get(0);
            assertFalse(row.connected());
            assertEquals("train12306", row.name());
            assertTrue(row.lastError().contains("未配置 url 或 command"), row.lastError());
        } finally {
            bridge.stop();
        }
    }
}