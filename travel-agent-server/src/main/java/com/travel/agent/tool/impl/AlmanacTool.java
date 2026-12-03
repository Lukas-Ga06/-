package com.travel.agent.tool.impl;

import com.travel.agent.service.almanac.AlmanacService;
import com.travel.agent.tool.AgentTool;
import com.travel.agent.tool.RiskLevel;
import com.travel.agent.tool.ToolArgs;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * query_almanac：查询某天的农历与黄历宜忌。
 *
 * <p>完全本地计算，不联网；结果自带固定免责提示，模型不得把黄历当作交通/天气/安全依据。
 */
@Component
@RequiredArgsConstructor
public class AlmanacTool implements AgentTool {

    private final AlmanacService almanacService;

    @Override
    public String getName() {
        return "query_almanac";
    }

    @Override
    public String getDescription() {
        return "查询指定日期的农历、干支与黄历宜忌（本地计算、不联网）；"
                + "date 格式 yyyy-MM-dd，省略则查今天；黄历仅作传统文化参考";
    }

    @Override
    public RiskLevel getRiskLevel() {
        return RiskLevel.LOW;
    }

    @Override
    public List<ToolParameter> getParameters() {
        return List.of(new ToolParameter("date", false, "string", "日期 yyyy-MM-dd，省略则查今天"));
    }

    /** 固定日期示例（春节），不会像「今天」那样随日期漂移而失效 */
    @Override
    public Map<String, Object> exampleArgs() {
        return Map.of("date", "2026-02-17");
    }

    @Override
    public Object execute(Map<String, Object> args) {
        String dateText = ToolArgs.string(args, "date");
        LocalDate date = dateText == null ? LocalDate.now() : LocalDate.parse(dateText);
        return almanacService.forDate(date);
    }
}