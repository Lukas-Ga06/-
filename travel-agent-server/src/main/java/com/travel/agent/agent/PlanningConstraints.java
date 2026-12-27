package com.travel.agent.agent;

import com.travel.agent.dto.PlanningInput;

import java.util.List;

/** 保留提交时的原始槽位，排程使用的默认值不能被当作用户指定的日期或预算。 */
public record PlanningConstraints(RequirementSlots slots, boolean family, Integer rooms,
                                  PlanningInput.Meals meals, Boolean includeIntercity,
                                  List<PlanningInput.Appointment> appointments) {

    public PlanningConstraints {
        appointments = appointments == null ? List.of() : List.copyOf(appointments);
    }

    public static PlanningConstraints from(PlanningInput input) {
        return new PlanningConstraints(RequirementSlots.fromPlanningInput(input),
                input.kids() > 0 || "kids".equals(input.companion()), input.rooms(), input.meals(),
                input.includeIntercity(), input.appointments());
    }
}
