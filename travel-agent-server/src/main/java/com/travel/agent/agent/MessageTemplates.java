package com.travel.agent.agent;

import com.travel.agent.dto.AgentDtos;
import com.travel.agent.dto.BudgetDtos;
import com.travel.agent.model.ProviderStatus;
import com.travel.agent.model.TransportCompareResult;
import com.travel.agent.model.TransportOption;
import com.travel.agent.model.WeatherInfo;
import com.travel.agent.model.almanac.AlmanacInfo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

/** Agent 回复文案模板（LLM 可用时会在此基础上润色） */
public final class MessageTemplates {

    private MessageTemplates() {
    }

    public static String planTrip(TripDraft draft, int attractions, int restaurants, boolean hasHotel, BigDecimal total) {
        StringBuilder sb = new StringBuilder();
        sb.append("已为你规划「").append(draft.getName()).append("」");
        if (draft.getStartDate() != null) {
            boolean sameYear = draft.getStartDate().getYear() == LocalDate.now().getYear();
            sb.append("（").append(draft.getStartDate().format(DateTimeFormatter.ofPattern(
                    sameYear ? "M月d日" : "yyyy年M月d日"))).append("出发");
            if (draft.getPartySize() != null && draft.getPartySize() > 0) {
                sb.append("，").append(draft.getPartySize()).append(" 人");
            }
            sb.append("）");
        }
        sb.append("：")
                .append(attractions).append("个景点、").append(restaurants).append("顿美食");
        if (hasHotel) {
            sb.append("，酒店已按你的偏好挑选");
        }
        sb.append("，预计总花费 ¥").append(total.stripTrailingZeros().toPlainString());
        if (draft.getBudget() != null) {
            sb.append(total.compareTo(draft.getBudget()) <= 0
                    ? "，在你 ¥" + draft.getBudget().stripTrailingZeros().toPlainString() + " 的预算内。"
                    : "，已尽量向 ¥" + draft.getBudget().stripTrailingZeros().toPlainString() + " 的预算靠拢。");
        }
        sb.append("请查看时间轴与地图，确认后即可保存行程。");
        return sb.toString();
    }

    /**
     * 黄历摘要：日期、农历、干支与出行宜忌，末尾固定附传统文化提示。
     *
     * <p>没有黄历信息时返回空串，调用方据此不追加任何文字；宜忌明细留在工具结果里，
     * 规划文案只给与出行相关的一句，避免把长列表塞进确认消息。
     */
    public static String almanacSummary(AlmanacInfo info) {
        if (info == null) {
            return "";
        }
        String solar = info.solarDate() == null ? ""
                : info.solarDate().format(DateTimeFormatter.ofPattern("yyyy年M月d日"));
        return "黄历参考（" + solar + "）：农历" + info.lunarDate() + "，" + info.ganzhi()
                + "，" + info.travelAdvice() + "。" + info.disclaimer();
    }

    /** 没有可用真实天气时的修改文案：<b>不提天气</b>。
     * 拿不到真实天气就绝不写「因为下雨」——那会让用户以为做过天气判断（ADR-006）。
     */
    public static String modify(List<String> replacements) {
        return modifyText(null, replacements);
    }

    /** 有真实预报时的修改文案（调用方不得传 null：没有天气时走 {@link #modify(List)}） */
    public static String modify(WeatherInfo weather, List<String> replacements) {
        return modifyText(weather, replacements);
    }

    /** 唯一实现：{@code weather} 为 null 表示本轮没有可用天气，此时不写任何天气结论 */
    private static String modifyText(WeatherInfo weather, List<String> replacements) {
        StringBuilder sb = new StringBuilder();
        if (weather != null && weather.isRainy()) {
            sb.append("明天").append(weather.city()).append("预计").append(weather.condition())
                    .append("（降雨概率 ").append(weather.rainProbability())
                    // 模拟天气只在测试/离线演示开关下出现，文案必须自报来源
                    .append(weather.isSimulated() ? "%，模拟天气" : "%").append("），");
        }
        sb.append("建议调整：").append(String.join("，", replacements)).append("。");
        sb.append("请在方案对比中确认修改。");
        return sb.toString();
    }

    /**
     * 交通对比摘要：只说查到的数字与口径，不替用户做选择。
     *
     * <p>火车最多列两趟、航班最多两班（再多会撑爆消息），自驾一条；任一侧不可用只写「暂无数据 + 原因」，
     * 不编数字。航班段只在结果带 flight 状态时出现：旧载荷（flight=null）不硬加一段「暂无航班」。
     * 票价与余票是查询当时的结果，所以末尾必须带时效提示。
     */
    public static String transportSummary(TransportCompareResult result) {
        if (result == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder("交通对比（").append(result.departure()).append(" → ")
                .append(result.destination());
        if (result.travelDate() != null) {
            sb.append(" · ").append(result.travelDate());
        }
        if (result.passengers() > 1) {
            sb.append("，").append(result.passengers()).append(" 人");
        }
        sb.append("）：");

        List<TransportOption> trains = result.options().stream()
                .filter(option -> "train".equals(option.type())).limit(2).toList();
        List<TransportOption> flights = result.options().stream()
                .filter(option -> "flight".equals(option.type())).limit(2).toList();
        List<TransportOption> driving = result.options().stream()
                .filter(option -> "driving".equals(option.type())).limit(1).toList();

        if (trains.isEmpty()) {
            sb.append("火车：").append(unavailable(result.train(), "暂无可用车次")).append("；");
        } else {
            sb.append("火车 ").append(trains.stream().map(MessageTemplates::optionLine)
                    .collect(Collectors.joining("；"))).append("；");
        }
        if (result.flight() != null) {
            if (flights.isEmpty()) {
                sb.append("航班：").append(unavailable(result.flight(), "暂无航班数据")).append("；");
            } else {
                sb.append("航班 ").append(flights.stream().map(MessageTemplates::optionLine)
                        .collect(Collectors.joining("；"))).append("；");
            }
        }
        if (driving.isEmpty()) {
            sb.append("自驾：").append(unavailable(result.driving(), "暂无路线数据")).append("。");
        } else {
            TransportOption option = driving.get(0);
            sb.append("自驾 ").append(option.costDescription())
                    .append("，全程约 ").append(option.durationMinutes() == null ? "-" : option.durationMinutes())
                    .append(" 分钟。");
        }
        if (!trains.isEmpty()) {
            sb.append("火车票价为 12306 查询结果，票价与余票可能变化，以 12306 为准。");
        }
        if (!flights.isEmpty()) {
            sb.append("航班为实时动态查询，仅供参考，不可预订。");
        }
        return sb.toString();
    }

    /** 火车与航班共用一行格式：编号 + 站/机场 + 时刻 + 时长 + 口径（都由 costDescription 给出） */
    private static String optionLine(TransportOption option) {
        return option.name() + " " + option.fromStation() + " " + option.departTime() + "→"
                + option.toStation() + " " + option.arriveTime()
                + (option.durationMinutes() == null ? "" : "（约 " + option.durationMinutes() + " 分钟）")
                + "，" + option.costDescription();
    }

    private static String unavailable(ProviderStatus status, String fallback) {
        if (status == null) {
            return fallback;
        }
        return status.hint() == null || status.hint().isBlank()
                ? "暂无数据"
                : "暂无数据（" + status.hint() + "）";
    }

    public static String budgetSummary(String tripName, int itemCount, AgentDtos.BudgetSummary budget, BigDecimal tripBudget) {
        StringBuilder sb = new StringBuilder("行程「").append(tripName).append("」共 ")
                .append(itemCount).append(" 项安排，预计总花费 ¥")
                .append(budget.getTotal().stripTrailingZeros().toPlainString());
        if (tripBudget != null) {
            sb.append(tripBudget.compareTo(budget.getTotal()) >= 0 ? "（预算 ¥" : "，已超出预算 ¥")
                    .append(tripBudget.stripTrailingZeros().toPlainString());
            sb.append(tripBudget.compareTo(budget.getTotal()) >= 0 ? "）" : "）");
        }
        if (budget.getBreakdown() != null && !budget.getBreakdown().isEmpty()) {
            sb.append("。分项：");
            budget.getBreakdown().forEach((type, cost) ->
                    sb.append(translateType(type)).append(" ¥").append(cost.stripTrailingZeros().toPlainString()).append("，"));
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    /** 预算执行：计划 / 预算 / 实际 / 偏差 + 分类对账（统一口径，供 Agent 与接口复用） */
    public static String budgetExecution(BudgetDtos.BudgetExecution e) {
        StringBuilder sb = new StringBuilder("行程「").append(e.getTripName()).append("」：计划 ¥")
                .append(plain(e.getPlanned()));
        if (e.getBudget() != null) {
            sb.append("，预算 ¥").append(plain(e.getBudget()));
        }
        sb.append("，已支出 ¥").append(plain(e.getActual()));
        if (e.getRemaining() != null) {
            sb.append(e.getRemaining().signum() >= 0 ? "，剩余预算 ¥" : "，已超预算 ¥")
                    .append(plain(e.getRemaining().abs()));
        }
        sb.append("；较计划").append(e.getVariance().signum() >= 0 ? "多" : "少")
                .append(" ¥").append(plain(e.getVariance().abs())).append("。");
        if (e.isPlanOverBudget()) {
            sb.append("⚠ 仅计划成本就已超出预算。");
        }
        if (!e.getCategories().isEmpty()) {
            sb.append(" 分项：").append(e.getCategories().stream()
                    .map(c -> c.getCategory() + " 计划 ¥" + plain(c.getPlanned())
                            + " / 实际 ¥" + plain(c.getActual()))
                    .collect(Collectors.joining("，"))).append("。");
        }
        return sb.toString();
    }

    private static String plain(BigDecimal value) {
        return value == null ? "0" : value.stripTrailingZeros().toPlainString();
    }

    public static String translateType(String type) {
        return switch (type) {
            case "hotel" -> "酒店";
            case "attraction" -> "景点";
            case "restaurant" -> "餐饮";
            case "transport" -> "交通";
            default -> type;
        };
    }

    public static final String HELP = """
            我是你的智能旅行助手，目前可用：
            ① 规划行程：「帮我规划上海三日游，2 人，预算 3000，酒店近地铁」
            ② 动态调整：「明天下雨，把户外景点换掉」（也可以先点选时间轴上的安排，说「这个换成类似的」）
            ③ 记账：「记一笔午餐 45 元」「微信付了 55 元打车」
            ④ 备忘：「记一下明天办签证」「我的备忘」
            ⑤ 预算查询：「现在花了多少钱？」
            ⑥ 旅游问答：「上海有什么适合亲子游的地方？」""";
}
