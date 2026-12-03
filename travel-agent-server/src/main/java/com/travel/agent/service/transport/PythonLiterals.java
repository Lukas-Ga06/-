package com.travel.agent.service.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Python 字面量解析器：飞常准 MCP 的 tools/call 返回文本是 Python dict repr
 * （单引号、True/False/None），不是 JSON。真实样本（2026-12-03 探针）：
 * <pre>
 * Flight search results: {'code': 200, 'message': 'Success', 'data': [...]}
 * </pre>
 *
 * <p>为什么不直接做引号替换：字段值（机场名、错误文案）可能含撇号或反斜杠，替换会损坏数据；
 * 这里的解析器按 Python 字面量语法严格解析，只接受 dict/list/str/int/float/bool/None——
 * 拒绝任意表达式求值。
 */
final class PythonLiterals {

    private final String text;
    private final ObjectMapper mapper;
    private final JsonNodeFactory nodes = JsonNodeFactory.instance;
    private int pos;

    private PythonLiterals(String text, ObjectMapper mapper) {
        this.text = text;
        this.mapper = mapper;
    }

    /**
     * 解析整段文本（前后空白允许，其余必须恰好是一个字面量）。
     *
     * @throws IllegalArgumentException 不是合法的 Python 字面量：调用方按「结构无法识别」降级，不吞成空结果
     */
    static JsonNode parse(String text, ObjectMapper mapper) {
        if (text == null) {
            throw new IllegalArgumentException("待解析文本为空");
        }
        PythonLiterals parser = new PythonLiterals(text, mapper);
        JsonNode value = parser.parseValue();
        parser.skipWhitespace();
        if (parser.pos != text.length()) {
            throw parser.error("字面量之后还有多余内容");
        }
        return value;
    }

    private JsonNode parseValue() {
        skipWhitespace();
        if (pos >= text.length()) {
            throw error("意外结束");
        }
        char ch = text.charAt(pos);
        return switch (ch) {
            case '{' -> parseDict();
            case '[' -> parseList();
            case '\'', '"' -> nodes.textNode(parseString());
            default -> parseScalar();
        };
    }

    private JsonNode parseScalar() {
        if (startsWith("True")) {
            pos += 4;
            return nodes.booleanNode(true);
        }
        if (startsWith("False")) {
            pos += 5;
            return nodes.booleanNode(false);
        }
        if (startsWith("None")) {
            pos += 4;
            return nodes.nullNode();
        }
        return parseNumber();
    }

    private JsonNode parseNumber() {
        int start = pos;
        if (pos < text.length() && (text.charAt(pos) == '-' || text.charAt(pos) == '+')) {
            pos++;
        }
        boolean decimal = false;
        while (pos < text.length()) {
            char ch = text.charAt(pos);
            if (Character.isDigit(ch)) {
                pos++;
            } else if (ch == '.' || ch == 'e' || ch == 'E' || ch == '+' || ch == '-') {
                decimal = true;
                pos++;
            } else {
                break;
            }
        }
        String raw = text.substring(start, pos);
        if (raw.isEmpty() || "-".equals(raw) || "+".equals(raw)) {
            throw error("不是数字字面量");
        }
        try {
            if (decimal) {
                return nodes.numberNode(Double.parseDouble(raw));
            }
            long value = Long.parseLong(raw);
            return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE
                    ? nodes.numberNode((int) value) : nodes.numberNode(value);
        } catch (NumberFormatException e) {
            throw error("数字格式非法: " + raw);
        }
    }

    private ObjectNode parseDict() {
        ObjectNode object = mapper.createObjectNode();
        pos++;
        skipWhitespace();
        if (peek() == '}') {
            pos++;
            return object;
        }
        while (true) {
            skipWhitespace();
            if (pos >= text.length() || (peek() != '\'' && peek() != '"')) {
                throw error("字典键必须是字符串");
            }
            String key = parseString();
            skipWhitespace();
            expect(':');
            object.set(key, parseValue());
            skipWhitespace();
            char ch = next();
            if (ch == '}') {
                return object;
            }
            if (ch != ',') {
                throw error("字典项之间缺少逗号");
            }
        }
    }

    private ArrayNode parseList() {
        ArrayNode array = mapper.createArrayNode();
        pos++;
        skipWhitespace();
        if (peek() == ']') {
            pos++;
            return array;
        }
        while (true) {
            array.add(parseValue());
            skipWhitespace();
            char ch = next();
            if (ch == ']') {
                return array;
            }
            if (ch != ',') {
                throw error("列表项之间缺少逗号");
            }
        }
    }

    private String parseString() {
        char quote = next();
        StringBuilder value = new StringBuilder();
        while (pos < text.length()) {
            char ch = text.charAt(pos++);
            if (ch == quote) {
                return value.toString();
            }
            if (ch != '\\') {
                value.append(ch);
                continue;
            }
            if (pos >= text.length()) {
                throw error("字符串转义不完整");
            }
            char escaped = text.charAt(pos++);
            switch (escaped) {
                case 'n' -> value.append('\n');
                case 't' -> value.append('\t');
                case 'r' -> value.append('\r');
                case '\\' -> value.append('\\');
                case '\'' -> value.append('\'');
                case '"' -> value.append('"');
                case 'u' -> value.append(parseUnicodeEscape());
                default -> value.append(escaped);
            }
        }
        throw error("字符串未闭合");
    }

    private char parseUnicodeEscape() {
        if (pos + 4 > text.length()) {
            throw error("\\u 转义不完整");
        }
        String hex = text.substring(pos, pos + 4);
        pos += 4;
        try {
            return (char) Integer.parseInt(hex, 16);
        } catch (NumberFormatException e) {
            throw error("\\u 转义非法: " + hex);
        }
    }

    private void skipWhitespace() {
        while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
            pos++;
        }
    }

    private char peek() {
        return pos < text.length() ? text.charAt(pos) : '\0';
    }

    private char next() {
        if (pos >= text.length()) {
            throw error("意外结束");
        }
        return text.charAt(pos++);
    }

    private void expect(char expected) {
        if (next() != expected) {
            throw error("期望 '" + expected + "'");
        }
    }

    private boolean startsWith(String token) {
        return text.startsWith(token, pos);
    }

    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException("Python 字面量解析失败（位置 " + pos + "）：" + message);
    }
}