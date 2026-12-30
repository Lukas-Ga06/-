package com.travel.agent.agent;

import com.travel.agent.dto.GuideDtos.CoordinateSystem;
import com.travel.agent.dto.GuideDtos.Slot;
import com.travel.agent.dto.GuideDtos.Unit;
import com.travel.agent.entity.ItineraryItem;

import java.math.BigDecimal;
import java.util.List;

record PlanningCandidate(String id, String name, String type, String city, String branch, String address,
                         Double lat, Double lng, CoordinateSystem system, int minutes, Integer day, Slot fixed,
                         Priority priority, BigDecimal price, Unit unit, BigDecimal cost, boolean manual,
                         List<String> evidence, List<String> tags) {
    enum Priority { FIXED, REQUIRED, SELECTED, CATALOG }

    PlanningCandidate {
        evidence = List.copyOf(evidence);
        tags = List.copyOf(tags);
    }

    boolean protectedItem() {
        return priority == Priority.REQUIRED || priority == Priority.FIXED;
    }

    boolean hotel() {
        return ItineraryItem.TYPE_HOTEL.equals(type);
    }

    boolean restaurant() {
        return ItineraryItem.TYPE_RESTAURANT.equals(type);
    }

    String label() {
        return branch == null || name.contains(branch) ? name : name + "（" + branch + "）";
    }

    Reference reference() {
        return new Reference(id, type, label(), priority, day, fixed, minutes, unit, manual, cost, evidence);
    }

    record Reference(String id, String type, String name, Priority priority, Integer day, Slot fixed, int minutes,
                     Unit unit, boolean manual, BigDecimal cost, List<String> evidence) {}
}
