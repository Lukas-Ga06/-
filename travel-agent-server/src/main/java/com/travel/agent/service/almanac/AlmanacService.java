package com.travel.agent.service.almanac;

import com.nlf.calendar.Lunar;
import com.nlf.calendar.Solar;
import com.travel.agent.model.almanac.AlmanacInfo;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

/**
 * 黄历查询：完全本地计算（lunar-java），不联网、不消耗模型调用。
 *
 * <p>结果只作传统文化参考：宜/忌词条原样返回，出行建议仅判断词条里是否出现「出行」，
 * 不把黄历结论用于交通、天气或安全判断。
 */
@Service
public class AlmanacService {

    /** 结果来源：写入 {@link AlmanacInfo#source()}，便于前端与问答标注数据口径 */
    public static final String SOURCE = "lunar-java（本地计算）";

    /** 固定提示语：所有对用户可见的黄历结果都必须带上 */
    public static final String DISCLAIMER = "黄历仅作传统文化参考，不构成交通、天气或安全判断依据。";

    private static final String TRAVEL = "出行";

    /**
     * 查询某天的黄历；{@code date == null} 返回 {@code null}（没有旅行日期时不生成黄历内容）。
     */
    public AlmanacInfo forDate(LocalDate date) {
        if (date == null) {
            return null;
        }
        Lunar lunar = Solar.fromYmd(date.getYear(), date.getMonthValue(), date.getDayOfMonth()).getLunar();
        List<String> suitable = lunar.getDayYi();
        List<String> unsuitable = lunar.getDayJi();
        String ganzhi = lunar.getYearInGanZhi() + "年 "
                + lunar.getMonthInGanZhi() + "月 "
                + lunar.getDayInGanZhi() + "日";
        return new AlmanacInfo(date, lunar.toString(), ganzhi, suitable, unsuitable,
                travelAdvice(suitable, unsuitable), SOURCE, DISCLAIMER);
    }

    /**
     * 只判断「出行」这一项：宜、忌同时出现时按忌处理（数据自相矛盾时取保守结论）。
     */
    private static String travelAdvice(List<String> suitable, List<String> unsuitable) {
        if (unsuitable != null && unsuitable.contains(TRAVEL)) {
            return "忌出行";
        }
        return suitable != null && suitable.contains(TRAVEL) ? "宜出行" : "未特别标注出行";
    }
}