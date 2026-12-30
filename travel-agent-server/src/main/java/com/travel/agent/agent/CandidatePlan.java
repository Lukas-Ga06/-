package com.travel.agent.agent;

import com.travel.agent.dto.AgentDtos;
import com.travel.agent.dto.GuideDtos.CoordinateSystem;
import com.travel.agent.entity.ItineraryItem;
import com.travel.agent.model.CityCatalog;
import com.travel.agent.service.BudgetService;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

final class CandidatePlan {
    private CandidatePlan() {}

    static AgentPlan assemble(AgentContext ctx, IntentResult intent, TripDraft draft, PlanningCandidateSet pool,
                              CandidateSchedule schedule, PlannerDraftSupport support, boolean model) {
        AgentPlan plan = AgentPlan.builder().planId(UUID.randomUUID().toString()).intent(intent.getIntent())
                .target(intent.getTarget()).tripDraft(draft)
                .city(new CityCatalog(draft.getDestination(), List.of(), List.of(), List.of()))
                .guideRevision(pool.revision())
                .commitments(pool.items().stream().filter(PlanningCandidate::protectedItem)
                        .map(PlanningCandidate::reference).toList())
                .focus(AgentDtos.AgentFocus.builder().type("itinerary").day(1).build()).build();
        var removed = new ArrayList<String>();
        var pending = new ArrayList<String>();
        Map<String, Optional<BigDecimal>> routes = new HashMap<>();
        BigDecimal total;
        do {
            pending.clear();
            plan.setOperations(operations(ctx, draft, schedule, pool.rooms(), support, routes, pending));
            total = BudgetService.sumPlannedCosts(PlanInspector.projectedItems(plan, List.of()));
        } while (total.compareTo(draft.getBudget()) > 0 && schedule.trim(removed));
        var notes = schedule.gaps();
        if (!removed.isEmpty()) notes.add("按预算精简了" + String.join("、", removed));
        if (Boolean.TRUE.equals(pool.intercity())) pending.add("往返大交通");
        if (Boolean.FALSE.equals(pool.intercity())) notes.add("预算不含往返大交通");
        if (pool.days() > 1 && schedule.ordered().stream().noneMatch(v -> v.item().hotel())) pending.add("住宿");
        plan.putExtra("total", total);
        plan.putExtra("days", pool.days());
        plan.putExtra("planner", model ? "model" : "rules");
        plan.setPendingCosts(List.copyOf(pending));
        var summaryLine = "已按核对结果安排" + draft.getDestination() + " " + pool.days() + " 天行程";
        String changes = notes.isEmpty() ? "" : String.join("；", notes) + "。";
        plan.putExtra("scheduleSummary", summaryLine + "。" + changes);
        String costs = pending.isEmpty() ? "预计费用" : "已知小计";
        String summary = summaryLine + "，"
                + costs + " ¥" + total.stripTrailingZeros().toPlainString() + "。";
        if (!pending.isEmpty()) summary += "待核实项目未计入金额：" + String.join("、", pending) + "。";
        plan.setReasoning(summary + changes);
        return plan;
    }

    private static List<PlanOperation> operations(AgentContext ctx, TripDraft draft, CandidateSchedule schedule, int rooms,
                                                   PlannerDraftSupport support, Map<String, Optional<BigDecimal>> cache,
                                                   List<String> pending) {
        var result = new ArrayList<PlanOperation>();
        CandidateSchedule.Visit previous = null;
        for (var visit : schedule.ordered()) {
            var item = visit.item();
            boolean located = item.lat() != null && item.lng() != null && item.system() == CoordinateSystem.GCJ02;
            if (previous != null && previous.day() == visit.day()) {
                var from = previous.item();
                if (located && from.lat() != null && from.lng() != null && from.system() == CoordinateSystem.GCJ02) {
                    String key = from.id() + "/" + item.id();
                    var fare = cache.computeIfAbsent(key,
                            k -> support.transferFare(ctx, from.lat(), from.lng(), item.lat(), item.lng()));
                    if (fare.isEmpty()) {
                        addOnce(pending, "转场待核实");
                    } else if (fare.get().signum() > 0) {
                        String leg = "市内交通 · " + from.name() + " → " + item.name();
                        var ride = ItineraryItem.builder().dayIndex(visit.day()).itemType(ItineraryItem.TYPE_TRANSPORT)
                                .title(leg).cost(fare.get()).description("相邻地点打车估算").build();
                        result.add(PlanOperation.builder().type(PlanOperation.ADD).draft(ride).detail(leg).build());
                    }
                } else {
                    addOnce(pending, "转场待核实");
                }
            }
            if (!located) addOnce(pending, "转场待核实");
            if (item.cost() == null) pending.add(visit.title() + "价格");
            var tags = new ArrayList<>(item.tags());
            if (item.protectedItem()) tags.add(item.fixed() != null ? "固定预约" : "必去");
            String detail = String.join("、", tags);
            if (item.hotel()) {
                detail += " · " + rooms + " 间 × " + BudgetService.nightsFor(draft.getDays()) + " 晚";
                if (item.unit() == com.travel.agent.dto.GuideDtos.Unit.TOTAL) detail += "（整单计一次）";
            }
            if (item.cost() == null) detail += " · 价格待核实";
            if (!located) detail += " · 转场待核实";
            var row = support.draft(draft.getStartDate(), visit.day(), item.type(), visit.title(),
                    CandidateSchedule.time(visit.start()), CandidateSchedule.time(visit.end()),
                    located ? item.lat() : null, located ? item.lng() : null, item.cost(), tags, detail);
            result.add(PlanOperation.builder().type(PlanOperation.ADD).candidate(item.reference()).draft(row).detail(detail).build());
            previous = visit;
        }
        return result;
    }

    private static void addOnce(List<String> list, String notice) {
        if (!list.contains(notice)) list.add(notice);
    }

    static boolean preserves(AgentPlan original, AgentPlan revised) {
        if (original.getCommitments() == null) return true;
        if (!Objects.equals(original.getGuideRevision(), revised.getGuideRevision())) return false;
        if (!Objects.equals(original.getCommitments(), revised.getCommitments())) return false;
        var found = new HashSet<PlanningCandidate.Reference>();
        var ids = new HashSet<String>();
        var start = original.getTripDraft().getStartDate();
        for (PlanOperation op : revised.getOperations()) {
            var row = op.getDraft();
            if (row == null || !PlanOperation.ADD.equals(op.getType())) return false;
            if (ItineraryItem.TYPE_TRANSPORT.equals(row.getItemType()) && op.getCandidate() == null) continue;
            var ref = op.getCandidate();
            int day = row.getDayIndex();
            if (ref == null || !ids.add(ref.id()) || day < 1 || day > original.getTripDraft().getDays()
                    || ref.day() != null && ref.day() != day || !ref.type().equals(row.getItemType())
                    || !(ref.name().equals(row.getTitle()) || row.getTitle().endsWith(" · " + ref.name()))
                    || !Objects.equals(ref.cost(), row.getCost()) || row.getStartTime() == null || row.getEndTime() == null
                    || !row.getStartTime().toLocalDate().equals(start.plusDays(day - 1L))
                    || !row.getEndTime().toLocalDate().equals(row.getStartTime().toLocalDate())
                    || Duration.between(row.getStartTime(), row.getEndTime()).toMinutes() != ref.minutes()) return false;
            var fixed = ref.fixed();
            if (fixed != null && (!row.getStartTime().toLocalTime().equals(LocalTime.parse(fixed.start()))
                    || !row.getEndTime().toLocalTime().equals(LocalTime.parse(fixed.end())))) return false;
            found.add(ref);
        }
        return found.containsAll(original.getCommitments());
    }
}
