package com.travel.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * MCP streamable HTTP 传输：POST JSON-RPC 到单一端点。
 * 响应可能是 application/json，也可能是 text/event-stream（逐个 data: 行里找与本请求 id 相同的那条）。
 * initialize 响应里若带 Mcp-Session-Id，后续请求原样携带。
 *
 * <p>自定义 Header（如托管服务的 Authorization）由构造器注入，每次请求与通知都携带；
 * 协议 Header（Content-Type / Accept / Mcp-Session-Id）保留给传输层，不允许被配置覆盖。
 */
@Slf4j
public class HttpMcpTransport implements McpTransport {

    private static final String SESSION_HEADER = "Mcp-Session-Id";
    /** 传输层自己负责的协议 Header：配置里出现一律拒绝，不做静默覆盖 */
    private static final Set<String> PROTOCOL_HEADERS =
            Set.of("content-type", "accept", SESSION_HEADER.toLowerCase(Locale.ROOT));
    /** RFC 9110 token：Header 名只允许这些字符，顺带挡住 CRLF 头注入 */
    private static final Pattern HEADER_NAME = Pattern.compile("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$");

    private final RestClient restClient;
    private final Map<String, String> customHeaders;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicLong idSeq = new AtomicLong();
    private volatile String sessionId;

    public HttpMcpTransport(String url, long timeoutMs) {
        this(url, timeoutMs, Map.of());
    }

    /**
     * @param customHeaders 每次请求都携带的自定义 Header（如托管 MCP 服务的 Authorization）；
     *                      名字非法、试图覆盖协议 Header 或值非单行时抛 {@link IllegalArgumentException}
     */
    public HttpMcpTransport(String url, long timeoutMs, Map<String, String> customHeaders) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5_000);
        factory.setReadTimeout((int) Math.max(timeoutMs, 5_000));
        this.restClient = RestClient.builder()
                .baseUrl(url)
                .requestFactory(factory)
                .build();
        this.customHeaders = normalizeHeaders(customHeaders);
    }

    /**
     * 校验并冻结自定义 Header。
     *
     * <p>空值直接丢弃：yml 里 {@code ${ENV:}} 未配置时就是空串，发出一个空 Authorization
     * 只会换来 401，不如按「未配置」处理。非法配置抛异常而不是静默跳过——悄悄丢掉鉴权 Header
     * 会得到一个极难定位的 401。
     */
    static Map<String, String> normalizeHeaders(Map<String, String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, String> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            String name = entry.getKey() == null ? "" : entry.getKey().trim();
            String value = entry.getValue();
            if (value == null || value.isBlank()) {
                continue;
            }
            if (!HEADER_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("MCP 自定义 Header 名非法（只允许 token 字符）: " + name);
            }
            if (PROTOCOL_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("MCP 自定义 Header 不允许覆盖协议 Header: " + name);
            }
            if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
                throw new IllegalArgumentException("MCP 自定义 Header 值必须是单行: " + name);
            }
            normalized.put(name, value);
        }
        return Map.copyOf(normalized);
    }

    @Override
    public JsonNode request(JsonNode requestBody) throws Exception {
        long id = idSeq.incrementAndGet();
        ((com.fasterxml.jackson.databind.node.ObjectNode) requestBody).put("id", id)
                .put("jsonrpc", "2.0");
        ResponseEntity<byte[]> response = restClient.post()
                .headers(this::applyHeaders)
                .body(requestBody.toString())
                .retrieve()
                .toEntity(byte[].class);
        String header = response.getHeaders().getFirst(SESSION_HEADER);
        if (header != null && !header.isBlank()) {
            sessionId = header;
        }
        MediaType contentType = response.getHeaders().getContentType();
        byte[] body = response.getBody() == null ? new byte[0] : response.getBody();
        if (contentType != null && contentType.isCompatibleWith(MediaType.TEXT_EVENT_STREAM)) {
            return parseSse(body, id);
        }
        if (body.length == 0) {
            throw new IOException("MCP 响应为空 (HTTP " + response.getStatusCode().value() + ")");
        }
        JsonNode node = mapper.readTree(new ByteArrayInputStream(body));
        if (!node.has("id")) {
            // 收到的是通知而非响应（部分宽松实现），当作成功但不携带结果
            return mapper.createObjectNode();
        }
        return node;
    }

    /** SSE 响应：data: 行逐条解析，返回 id 匹配的那条 JSON-RPC 响应 */
    private JsonNode parseSse(byte[] body, long id) throws IOException {
        String text = new String(body, StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            line = line.trim();
            if (!line.startsWith("data:")) {
                continue;
            }
            String payload = line.substring(5).trim();
            if (payload.isEmpty()) {
                continue;
            }
            try {
                JsonNode node = mapper.readTree(payload);
                if (node.has("id") && node.path("id").asLong(-1) == id) {
                    return node;
                }
            } catch (IOException ignored) {
                // 非本请求的注释行/心跳，跳过
            }
        }
        throw new IOException("MCP SSE 响应中未找到 id=" + id + " 的结果");
    }

    @Override
    public void notify(JsonNode notification) throws Exception {
        ((com.fasterxml.jackson.databind.node.ObjectNode) notification).put("jsonrpc", "2.0");
        restClient.post()
                .headers(this::applyHeaders)
                .body(notification.toString())
                .retrieve()
                .toBodilessEntity();
    }

    /** 协议 Header 先落，自定义 Header 后写；两者不可能同名（构造期已拒绝协议名）。 */
    private void applyHeaders(HttpHeaders headers) {
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(HttpHeaders.ACCEPT, "application/json, text/event-stream");
        if (sessionId != null) {
            headers.set(SESSION_HEADER, sessionId);
        }
        for (Map.Entry<String, String> entry : customHeaders.entrySet()) {
            headers.set(entry.getKey(), entry.getValue());
        }
    }

    @Override
    public void close() {
        // HTTP 无持久连接需要清理
    }
}
