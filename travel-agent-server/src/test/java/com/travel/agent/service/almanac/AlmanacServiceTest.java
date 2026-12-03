package com.travel.agent.service.almanac;

import com.travel.agent.model.almanac.AlmanacInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 黄历数据契约：固定日期断言公历转农历（含闰月、年末、春节附近）与宜忌词条，
 * 确保升级 lunar-java 时能发现数据漂移；全程本地计算，不访问网络。
 */
class AlmanacServiceTest {

    private final AlmanacService service = new AlmanacService();

    @Test
    @DisplayName("闰月：2025-07-25 是闰六月初一，不能被折算成六月")
    void convertsLeapMonth() {
        AlmanacInfo info = service.forDate(LocalDate.of(2025, 7, 25));

        assertThat(info.lunarDate()).isEqualTo("二〇二五年闰六月初一");
        assertThat(info.lunarDate()).contains("闰六月");
        assertThat(info.solarDate()).isEqualTo(LocalDate.of(2025, 7, 25));
    }

    @Test
    @DisplayName("春节边界：2026-02-17 是正月初一，宜忌词条来自所选库")
    void convertsSpringFestival() {
        AlmanacInfo info = service.forDate(LocalDate.of(2026, 2, 17));

        assertThat(info.lunarDate()).isEqualTo("二〇二六年正月初一");
        assertThat(info.ganzhi()).isEqualTo("丙午年 庚寅月 壬戌日");
        assertThat(info.suitable()).contains("祭祀");
        assertThat(info.unsuitable()).contains("嫁娶");
        assertThat(info.travelAdvice()).isEqualTo("未特别标注出行");
    }

    @Test
    @DisplayName("年末：2026-12-31 仍是二〇二六年冬月廿三")
    void convertsYearEnd() {
        AlmanacInfo info = service.forDate(LocalDate.of(2026, 12, 31));

        assertThat(info.lunarDate()).isEqualTo("二〇二六年冬月廿三");
        assertThat(info.ganzhi()).isEqualTo("丙午年 庚子月 己卯日");
    }

    @Test
    @DisplayName("宜事含出行时给出「宜出行」")
    void advisesTravelWhenSuitable() {
        AlmanacInfo info = service.forDate(LocalDate.of(2026, 12, 3));

        assertThat(info.suitable()).contains("出行");
        assertThat(info.unsuitable()).contains("开市");
        assertThat(info.travelAdvice()).isEqualTo("宜出行");
    }

    @Test
    @DisplayName("忌事含出行时给出「忌出行」，不因为宜事为空而漏判")
    void advisesAgainstTravelWhenTaboo() {
        AlmanacInfo info = service.forDate(LocalDate.of(2026, 12, 14));

        assertThat(info.unsuitable()).contains("出行");
        assertThat(info.suitable()).doesNotContain("出行");
        assertThat(info.travelAdvice()).isEqualTo("忌出行");
    }

    @Test
    @DisplayName("没有日期不生成黄历内容")
    void nullDateReturnsNull() {
        assertThat(service.forDate(null)).isNull();
    }

    @Test
    @DisplayName("结果自带来源与固定免责提示")
    void carriesSourceAndDisclaimer() {
        AlmanacInfo info = service.forDate(LocalDate.of(2026, 12, 3));

        assertThat(info.source()).isEqualTo(AlmanacService.SOURCE);
        assertThat(info.disclaimer()).isEqualTo(AlmanacService.DISCLAIMER);
        assertThat(info.disclaimer()).contains("传统文化参考");
    }
}