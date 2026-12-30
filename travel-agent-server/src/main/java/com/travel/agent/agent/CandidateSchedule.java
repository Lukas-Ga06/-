package com.travel.agent.agent;

import com.travel.agent.agent.PlanningCandidate.Priority;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class CandidateSchedule {
    static final List<String> MEALS = List.of("早餐", "午餐", "晚餐");
    private static final int[] START = {420, 690, 1050};
    private static final int[] END = {600, 870, 1260};

    record Visit(PlanningCandidate item, int day, int start, int end) {
        int meal() {
            if (item.restaurant()) {
                for (int i = 0; i < START.length; i++) {
                    if (start >= START[i] && end <= END[i]) return i;
                }
            }
            return -1;
        }

        String title() {
            String prefix = item.hotel() ? "入住 · " : meal() < 0 ? "" : MEALS.get(meal()) + " · ";
            return prefix + item.label();
        }
    }

    private final PlanningCandidateSet pool;
    private final List<Visit> visits = new ArrayList<>();
    private final Set<String> used = new HashSet<>();
    private final List<String> conflicts = new ArrayList<>();

    CandidateSchedule(PlanningCandidateSet pool) {
        this.pool = pool;
    }

    List<String> conflicts() {
        return List.copyOf(conflicts);
    }

    List<Visit> ordered() {
        return visits.stream().sorted(Comparator.comparingInt(Visit::day).thenComparingInt(Visit::start)).toList();
    }

    static CandidateSchedule rules(PlanningCandidateSet pool) {
        var result = new CandidateSchedule(pool);
        var ordered = pool.items().stream().sorted(Comparator.comparing(PlanningCandidate::priority)
                .thenComparing(c -> c.day() == null)
                .thenComparing(c -> !c.hotel())
                .thenComparing(c -> !c.restaurant())
                .thenComparing(Comparator.comparingInt(PlanningCandidate::minutes).reversed())).toList();
        for (var item : ordered) {
            if (!result.place(item) && item.protectedItem()) {
                String issue = "没有可用时段，请调整日期、预约或停留时长";
                if (item.hotel()) {
                    issue = pool.days() == 1 ? "无法安排入住。单日游没有住宿晚数，请增加天数或取消必去。"
                            : "请核对入住日期、可用时段或重复入住安排。";
                }
                result.conflicts.add("「" + item.label() + "」" + issue);
            }
        }
        return result;
    }

    private boolean place(PlanningCandidate item) {
        if (item.fixed() != null) {
            var fixed = item.fixed();
            return add(item, fixed.day(), minute(fixed.start()), minute(fixed.end()));
        }
        if (item.restaurant()) {
            for (int meal = 0; meal < MEALS.size(); meal++) {
                if (count(meal) >= pool.meals().get(meal)) continue;
                if (findSpace(item, START[meal], END[meal], meal)) return true;
            }
            return item.protectedItem() && findSpace(item, 480, 1320, -1);
        }
        if (item.hotel()) return findSpace(item, 840, 1380, -1) || findSpace(item, 480, 840, -1);
        return findSpace(item, 540, 1140, -1) || (item.protectedItem() && findSpace(item, 420, 1320, -1));
    }

    private boolean findSpace(PlanningCandidate item, int begin, int end, int meal) {
        int first = item.day() == null ? 1 : item.day();
        int last = item.day() == null ? pool.days() : first;
        for (int day = first; day <= last; day++) {
            if (meal >= 0 && mealTaken(day, meal)) continue;
            if (!item.protectedItem() && !item.hotel() && !item.restaurant() && full(day)) continue;
            int start = begin;
            for (var placed : ordered()) {
                if (placed.day() != day || placed.end() + 20 <= start) continue;
                if (start + item.minutes() + 20 <= placed.start()) break;
                start = placed.end() + 20;
            }
            if (start + item.minutes() <= end && add(item, day, start, start + item.minutes())) return true;
        }
        return false;
    }

    boolean add(PlanningCandidate item, int day, int start, int end) {
        if (day < 1 || day > pool.days() || start < 0 || end >= 1440 || end - start != item.minutes()
                || (item.day() != null && item.day() != day) || used.contains(item.id())) return false;
        if (item.hotel() && (day != 1 || pool.days() == 1 || visits.stream().anyMatch(v -> v.item().hotel()))) return false;
        var fixed = item.fixed();
        if (fixed != null && (start != minute(fixed.start()) || end != minute(fixed.end()))) return false;
        if (visits.stream().anyMatch(v -> v.day() == day && v.start() < end && start < v.end())) return false;
        Visit visit = new Visit(item, day, start, end);
        if (!item.protectedItem() && !item.hotel()) {
            if (!item.restaurant() && full(day)) return false;
            if (item.restaurant() && (visit.meal() < 0 || mealTaken(day, visit.meal())
                    || count(visit.meal()) >= pool.meals().get(visit.meal()))) return false;
        }
        used.add(item.id());
        visits.add(visit);
        return true;
    }

    private boolean full(int day) {
        return visits.stream().filter(v -> v.day() == day && !v.item().hotel() && !v.item().restaurant()
                && !v.item().id().startsWith("f")).count() >= pool.dailyVisits();
    }

    private boolean mealTaken(int day, int meal) {
        return visits.stream().anyMatch(v -> v.day() == day && v.meal() == meal);
    }

    private long count(int meal) {
        return visits.stream().filter(v -> v.meal() == meal).count();
    }

    boolean covers(CandidateSchedule baseline) {
        if (visits.isEmpty()) return false;
        for (var v : baseline.visits) {
            if ((v.item().priority() != Priority.CATALOG || v.item().hotel()) && !used.contains(v.item().id())) return false;
        }
        for (int i = 0; i < MEALS.size(); i++) {
            if (count(i) < baseline.count(i)) return false;
        }
        return true;
    }

    boolean trim(List<String> removed) {
        if (visits.size() <= 1) return false;
        Visit choice = visits.stream().filter(v -> !v.item().protectedItem() && !v.item().hotel()
                        && !v.item().restaurant() && v.item().cost() != null && v.item().cost().signum() > 0)
                .filter(v -> visits.stream().anyMatch(other -> other != v && other.day() == v.day()
                        && !other.item().restaurant() && !other.item().hotel()))
                .max(Comparator.comparing((Visit v) -> v.item().priority()).thenComparing(v -> v.item().cost()))
                .orElse(null);
        if (choice == null) return false;
        visits.remove(choice);
        used.remove(choice.item().id());
        removed.add(choice.title());
        return true;
    }

    List<String> gaps() {
        List<String> result = new ArrayList<>();
        if (pool.days() > 1 && visits.stream().noneMatch(v -> v.item().hotel())) result.add("住宿待补充");
        for (int i = 0; i < MEALS.size(); i++) {
            long missing = pool.meals().get(i) - count(i);
            if (missing > 0) result.add(MEALS.get(i) + "缺 " + missing + " 餐");
        }
        for (var item : pool.items()) {
            if (item.priority() == Priority.SELECTED && !used.contains(item.id())) result.add("未安排「" + item.label() + "」");
        }
        for (int i = 1; i <= pool.days(); i++) {
            int day = i;
            if (visits.stream().noneMatch(v -> v.day() == day)) result.add("第 " + day + " 天待补充");
        }
        return result;
    }

    static int minute(String time) {
        return LocalTime.parse(time).toSecondOfDay() / 60;
    }

    static String time(int minute) {
        return LocalTime.ofSecondOfDay(minute * 60L).toString();
    }
}
