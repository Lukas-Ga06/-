package com.travel.agent.agent;

import com.travel.agent.dto.GuideDtos;
import com.travel.agent.dto.PlanningInput;
import com.travel.agent.service.guide.GuidePreviewService.Reviewed;

import java.util.List;

/** 保留提交时的原始槽位，排程使用的默认值不能被当作用户指定的日期或预算。 */
public record PlanningConstraints(RequirementSlots slots, boolean family, Integer rooms,
                                  PlanningInput.Meals meals, Boolean includeIntercity,
                                  List<PlanningInput.Appointment> appointments, List<GuideDtos.Candidate> candidates,
                                  List<String> excluded, int kids, Integer revision, String pace) {

    public PlanningConstraints {
        appointments = appointments == null ? List.of() : List.copyOf(appointments);
        candidates = List.copyOf(candidates);
        excluded = List.copyOf(excluded);
    }

    boolean usesCandidates() {
        return !candidates.isEmpty() || !appointments.isEmpty() || rooms != null || includeIntercity != null
                || (meals != null && (meals.breakfast() != null || meals.lunch() != null || meals.dinner() != null));
    }

    public static PlanningConstraints from(PlanningInput input) {
        return from(input, new Reviewed(List.of(), List.of()));
    }

    public static PlanningConstraints from(PlanningInput input, Reviewed reviewed) {
        return new PlanningConstraints(RequirementSlots.fromPlanningInput(input),
                input.kids() > 0 || "kids".equals(input.companion()), input.rooms(), input.meals(),
                input.includeIntercity(), input.appointments(), reviewed.candidates(), reviewed.excluded(), input.kids(),
                input.guideSelection() == null ? null : input.guideSelection().revision(), input.pace());
    }
}
