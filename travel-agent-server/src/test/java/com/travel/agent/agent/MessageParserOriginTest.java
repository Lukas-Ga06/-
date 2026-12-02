package com.travel.agent.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 出发地抽取：显式「出发地：X」与「从X出发」句式（FR-01 槽位的 origin 来源）。
 * 剥取口径（stripOriginClause 不误吞目的地）由 guessCityName 的既有用例覆盖。
 */
class MessageParserOriginTest {

    @Test
    @DisplayName("显式写法：结构化表单编译出的「出发地：上海」")
    void parsesExplicitOriginLine() {
        assertThat(MessageParser.extractOrigin("出发地：上海")).isEqualTo("上海");
        assertThat(MessageParser.extractOrigin("目的地：杭州\n出发地: 南京\n玩三天")).isEqualTo("南京");
    }

    @Test
    @DisplayName("「从X出发去/到Y」抽出发地，目的地侧不受影响")
    void parsesFromClause() {
        assertThat(MessageParser.extractOrigin("从南京出发去扬州镇江")).isEqualTo("南京");
        assertThat(MessageParser.extractOrigin("明天从太原出发到香港玩三天")).isEqualTo("太原");
        assertThat(MessageParser.extractOrigin("由杭州启程前往苏州")).isEqualTo("杭州");
    }

    @Test
    @DisplayName("「X出发的Y」无介词句式也能抽")
    void parsesBareDeparture() {
        assertThat(MessageParser.extractOrigin("北京出发的杭州周末游")).isEqualTo("北京");
    }

    @Test
    @DisplayName("没有出发信息返回 null")
    void returnsNullWithoutOriginClause() {
        assertThat(MessageParser.extractOrigin("帮我规划杭州三日游，2个人")).isNull();
        assertThat(MessageParser.extractOrigin("我在广州，想去成都")).isNull();
        assertThat(MessageParser.extractOrigin(null)).isNull();
        assertThat(MessageParser.extractOrigin("   ")).isNull();
    }

    @Test
    @DisplayName("误报防护：时间词/停用词/动宾短语不是出发地")
    void rejectsNonCityOrigins() {
        assertThat(MessageParser.extractOrigin("从明天开始规划杭州行程")).isNull();
        assertThat(MessageParser.extractOrigin("从两人出发去杭州")).isNull();
        assertThat(MessageParser.extractOrigin("从大家的角度出发考虑一下")).isNull();
    }
}
