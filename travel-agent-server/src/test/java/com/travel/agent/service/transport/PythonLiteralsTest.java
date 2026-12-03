package com.travel.agent.service.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Python 字面量解析器的边界：只认 dict/list/str/数字/bool/None，不做任意表达式求值。
 * 服务端文本是 Python repr（单引号），先转 JSON 再解析会在值含撇号时损坏数据，这组用例锁住严格解析。
 */
class PythonLiteralsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("dict + list + 单引号字符串")
    void parsesDictAndList() {
        JsonNode node = PythonLiterals.parse(
                "{'code': 200, 'message': 'Success', 'data': [{'FlightNo': 'MU5101'}, {'FlightNo': 'CA1501'}]}",
                MAPPER);

        assertEquals(200, node.path("code").asInt());
        assertEquals("Success", node.path("message").asText());
        assertTrue(node.path("data").isArray());
        assertEquals("MU5101", node.path("data").get(0).path("FlightNo").asText());
        assertEquals("CA1501", node.path("data").get(1).path("FlightNo").asText());
    }

    @Test
    @DisplayName("bool / None / 浮点 / 负数 与 JSON 语义一致")
    void parsesScalars() {
        JsonNode node = PythonLiterals.parse("True", MAPPER);
        assertTrue(node.asBoolean());

        assertFalse(PythonLiterals.parse("False", MAPPER).asBoolean());
        assertTrue(PythonLiterals.parse("None", MAPPER).isNull());
        assertEquals(0.5, PythonLiterals.parse("0.5", MAPPER).asDouble());
        assertEquals(-3, PythonLiterals.parse("-3", MAPPER).asInt());
    }

    @Test
    @DisplayName("字符串内的撇号与反斜杠转义不会损坏值")
    void handlesEscapes() {
        JsonNode node = PythonLiterals.parse("{'name': 'O\\'Brien', 'path': 'a\\\\b', 'zh': '\\u4e2d\\u6587'}", MAPPER);

        assertEquals("O'Brien", node.path("name").asText());
        assertEquals("a\\b", node.path("path").asText());
        assertEquals("中文", node.path("zh").asText());
    }

    @Test
    @DisplayName("中文值原样保留")
    void keepsChineseValues() {
        JsonNode node = PythonLiterals.parse("{'error': '暂无数据'}", MAPPER);
        assertEquals("暂无数据", node.path("error").asText());
    }

    @Test
    @DisplayName("非法输入抛 IllegalArgumentException，调用方按「结构无法识别」降级")
    void rejectsMalformedInput() {
        assertThrows(IllegalArgumentException.class, () -> PythonLiterals.parse("{'a': 1} trailing", MAPPER));
        assertThrows(IllegalArgumentException.class, () -> PythonLiterals.parse("{'a': 'unclosed}", MAPPER));
        assertThrows(IllegalArgumentException.class, () -> PythonLiterals.parse("{1: 2}", MAPPER));
        assertThrows(IllegalArgumentException.class, () -> PythonLiterals.parse("", MAPPER));
        assertThrows(IllegalArgumentException.class, () -> PythonLiterals.parse(null, MAPPER));
    }
}