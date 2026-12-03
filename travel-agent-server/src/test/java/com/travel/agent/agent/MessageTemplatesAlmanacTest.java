package com.travel.agent.agent;

import com.travel.agent.model.almanac.AlmanacInfo;
import com.travel.agent.service.almanac.AlmanacService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 黄历摘要的文案契约：日期、农历、干支与出行建议都必须来自黄历结果，
 * 并固定带「传统文化参考」提示；没有黄历信息时不追加任何文字。
 */
class MessageTemplatesAlmanacTest {

    private static AlmanacInfo info(String advice) {
        return new AlmanacInfo(
                LocalDate.of(2026, 12, 3),
                "二〇二六年十月廿五",
                "丙午年 己亥月 辛亥日",
                List.of("祭祀", "出行"),
                List.of("开市", "动土"),
                advice,
                AlmanacService.SOURCE,
                AlmanacService.DISCLAIMER);
    }

    @Test
    @DisplayName("有黄历：农历、干支、出行建议与免责提示齐全，不出现 null")
    void summaryCarriesFactsAndDisclaimer() {
        String text = MessageTemplates.almanacSummary(info("宜出行"));

        assertThat(text).contains("黄历参考（2026年12月3日）");
        assertThat(text).contains("农历二〇二六年十月廿五");
        assertThat(text).contains("丙午年 己亥月 辛亥日");
        assertThat(text).contains("宜出行");
        assertThat(text).contains(AlmanacService.DISCLAIMER);
        assertThat(text).doesNotContain("null");
    }

    @Test
    @DisplayName("没有黄历信息时不生成任何文字")
    void emptyWithoutInfo() {
        assertThat(MessageTemplates.almanacSummary(null)).isEmpty();
    }
}