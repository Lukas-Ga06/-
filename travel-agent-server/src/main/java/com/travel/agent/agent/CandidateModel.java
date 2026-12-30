package com.travel.agent.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.llm.LlmMessage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

final class CandidateModel {
    private static final Set<String> ALLOWED = Set.of("id", "day", "start", "end", "reason");
    private static final String SYSTEM = """
            你是旅行排程助手。仅返回 JSON 数组，每项只含 id、整数 day、start、end 和可选 reason。
            时间使用 HH:mm。依据参考安排优化节奏。仅用候选编号，不重复，不改时长、限定日期或固定预约。
            保留参考中的用户选择、住宿与餐次。每天安排避免重叠，留出转场时间。不得提供价格、名称或其他字段。
            """;

    private CandidateModel() {}

    record Prompt(String template, Integer revision, List<LlmMessage> messages, double temperature) {}

    static Prompt prompt(PlanningCandidateSet pool, CandidateSchedule baseline) {
        StringBuilder text = new StringBuilder("天数 ").append(pool.days()).append("，早午晚餐数 ").append(pool.meals())
                .append("，每日常规游览上限 ").append(pool.dailyVisits())
                .append("\n候选 id 类型 优先级 时长分钟 限定日期 固定时间\n");
        for (var item : pool.items()) {
            text.append(item.id()).append(' ').append(item.type()).append(' ').append(item.priority()).append(' ')
                    .append(item.minutes()).append(' ').append(item.day() == null ? "-" : item.day()).append(' ');
            if (item.fixed() != null) text.append(item.fixed().start()).append('-').append(item.fixed().end());
            text.append('\n');
        }
        text.append("参考安排 id day start end\n");
        for (var visit : baseline.ordered()) {
            text.append(visit.item().id()).append(' ').append(visit.day()).append(' ')
                    .append(CandidateSchedule.time(visit.start())).append(' ').append(CandidateSchedule.time(visit.end())).append('\n');
        }
        return new Prompt("guide-schedule-v1", pool.revision(), List.of(LlmMessage.system(SYSTEM),
                LlmMessage.user(text.toString())), 0.2);
    }

    static CandidateSchedule parse(ObjectMapper mapper, String raw, PlanningCandidateSet pool, CandidateSchedule baseline) {
        if (raw == null || raw.length() > 64000) return null;
        JsonNode rows;
        try {
            rows = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(raw);
        } catch (JsonProcessingException invalid) {
            return null;
        }
        if (rows == null || !rows.isArray() || rows.size() > pool.items().size()) return null;
        var visits = new ArrayList<CandidateSchedule.Visit>();
        for (JsonNode row : rows) {
            if (!row.isObject() || !row.path("id").isTextual() || !row.path("day").isInt()
                    || row.has("reason") && !row.get("reason").isTextual()) return null;
            var fields = new ArrayList<String>();
            row.fieldNames().forEachRemaining(fields::add);
            if (!ALLOWED.containsAll(fields)) return null;
            String id = row.get("id").asText();
            var candidate = pool.items().stream().filter(c -> c.id().equals(id)).findFirst();
            String start = row.path("start").asText();
            String end = row.path("end").asText();
            if (candidate.isEmpty() || !time(start) || !time(end)) return null;
            visits.add(new CandidateSchedule.Visit(candidate.get(), row.get("day").asInt(),
                    CandidateSchedule.minute(start), CandidateSchedule.minute(end)));
        }
        // 和规则排程一样先占用预约与必去名额，不能由模型的行顺序决定餐次和游览上限。
        visits.sort(Comparator.comparing(v -> v.item().priority()));
        var schedule = new CandidateSchedule(pool);
        for (var v : visits) {
            if (!schedule.add(v.item(), v.day(), v.start(), v.end())) return null;
        }
        return schedule.covers(baseline) ? schedule : null;
    }

    private static boolean time(String value) {
        return value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]");
    }
}
