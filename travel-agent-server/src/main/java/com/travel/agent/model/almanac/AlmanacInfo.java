package com.travel.agent.model.almanac;

import java.time.LocalDate;
import java.util.List;

/**
 * 某一天的黄历信息（本地历法计算结果）。
 *
 * <p>只作传统文化参考：{@link #travelAdvice} 由宜/忌列表里是否出现「出行」得出，
 * 不代替交通、天气与安全判断；{@link #disclaimer} 是必须随结果一起展示的固定提示语。
 *
 * <p>JSON 形状直接进模型上下文与前端黄历卡：日期用 ISO，宜/忌保留所选库的原始词条，
 * 不在模型层改写词义。
 */
public record AlmanacInfo(
        LocalDate solarDate,
        String lunarDate,
        String ganzhi,
        List<String> suitable,
        List<String> unsuitable,
        String travelAdvice,
        String source,
        String disclaimer
) {

    public AlmanacInfo {
        suitable = suitable == null ? List.of() : List.copyOf(suitable);
        unsuitable = unsuitable == null ? List.of() : List.copyOf(unsuitable);
    }
}