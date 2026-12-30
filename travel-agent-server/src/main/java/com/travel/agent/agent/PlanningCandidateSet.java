package com.travel.agent.agent;

import com.travel.agent.dto.GuideDtos;
import com.travel.agent.dto.GuideDtos.Candidate;
import com.travel.agent.dto.GuideDtos.CoordinateSystem;
import com.travel.agent.dto.GuideDtos.Slot;
import com.travel.agent.dto.GuideDtos.Unit;
import com.travel.agent.model.CityCatalog;
import com.travel.agent.service.BudgetService;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import static com.travel.agent.agent.PlanningCandidate.Priority;
import static com.travel.agent.entity.ItineraryItem.TYPE_ATTRACTION;
import static com.travel.agent.entity.ItineraryItem.TYPE_HOTEL;
import static com.travel.agent.entity.ItineraryItem.TYPE_RESTAURANT;

record PlanningCandidateSet(List<PlanningCandidate> items, int days, int rooms, List<Integer> meals,
                            Boolean intercity, Integer revision, int dailyVisits) {
    PlanningCandidateSet {
        items = List.copyOf(items);
        meals = List.copyOf(meals);
    }

    static PlanningCandidateSet build(PlanningConstraints input, CityCatalog city, TripDraft draft) {
        int days = draft.getDays();
        int party = draft.getPartySize();
        int rooms = input.rooms() == null ? BudgetService.roomsFor(party) : input.rooms();
        var items = new ArrayList<PlanningCandidate>();
        Set<String> reserved = new HashSet<>();
        input.excluded().forEach(n -> reserved.add(key(n)));
        for (var a : input.appointments()) {
            var slot = new Slot(a.day(), a.start(), a.end());
            items.add(new PlanningCandidate("f" + items.size(), a.title().strip(), TYPE_ATTRACTION, city.name(),
                    null, null, null, null, null, minutes(slot), slot.day(), slot, Priority.FIXED, null, null,
                    null, false, List.of(), List.of("固定预约")));
            reserved.add(key(a.title()));
        }
        for (var c : input.candidates()) {
            reserved.add(key(c.name()));
            c.evidence().forEach(e -> reserved.add(key(e.name())));
            PlanningCandidate item = fromGuide(c, input, draft, rooms);
            items.add(item);
        }
        if (days > 1 && items.stream().noneMatch(PlanningCandidate::hotel)) {
            var limit = BudgetService.roomRateLimit(draft.getBudget(), days, party, rooms);
            var available = city.hotels().stream().filter(h -> !reserved.contains(key(h.name())))
                    .sorted(Comparator.comparingDouble(com.travel.agent.model.Hotel::pricePerNight)).toList();
            if (!available.isEmpty()) {
                var hotel = available.stream().filter(h -> BigDecimal.valueOf(h.pricePerNight()).compareTo(limit) <= 0)
                        .filter(h -> !draft.getPreferences().contains("酒店近地铁") || h.nearSubway())
                        .findFirst().orElse(available.get(0));
                BigDecimal price = BigDecimal.valueOf(hotel.pricePerNight());
                items.add(catalog("h0", hotel.name(), TYPE_HOTEL, city.name(), hotel.lat(), hotel.lng(), 30,
                        price, BudgetService.lodgingCost(price, days, party, rooms), List.of("酒店")));
            }
        }
        for (var a : city.attractions()) {
            if (!reserved.add(key(a.name()))) continue;
            var price = BigDecimal.valueOf(a.ticket());
            items.add(catalog("a" + items.size(), a.name(), TYPE_ATTRACTION, city.name(), a.lat(), a.lng(),
                    Math.max(30, (int) Math.round(a.durationHours() * 60)), price,
                    BudgetService.perPerson(price, party), a.tagsWithVenue()));
        }
        for (var r : city.restaurants()) {
            if (!reserved.add(key(r.name()))) continue;
            var price = BigDecimal.valueOf(r.avgCost());
            items.add(catalog("r" + items.size(), r.name(), TYPE_RESTAURANT, city.name(), r.lat(), r.lng(), 60,
                    price, BudgetService.perPerson(price, party), List.of(r.cuisine())));
        }
        var m = input.meals();
        var meals = List.of(m == null || m.breakfast() == null ? 0 : m.breakfast(),
                m == null || m.lunch() == null ? days : m.lunch(),
                m == null || m.dinner() == null ? days : m.dinner());
        return new PlanningCandidateSet(items, days, rooms, meals, input.includeIntercity(), input.revision(),
                "relaxed".equals(input.pace()) ? 1 : "packed".equals(input.pace()) ? 3 : 2);
    }

    private static PlanningCandidate catalog(String id, String name, String type, String city, double lat, double lng,
                                             int minutes, BigDecimal price, BigDecimal cost, List<String> tags) {
        boolean hotel = TYPE_HOTEL.equals(type);
        return new PlanningCandidate(id, name, type, city, null, null, lat, lng, CoordinateSystem.GCJ02,
                minutes, hotel ? 1 : null, null, Priority.CATALOG, price, hotel ? Unit.ROOM_NIGHT : Unit.PERSON,
                cost, false, List.of(), tags);
    }

    private static PlanningCandidate fromGuide(Candidate c, PlanningConstraints input, TripDraft draft, int rooms) {
        var places = c.evidence().stream().map(GuideDtos.GuideEvidence::place).toList();
        String branch = places.stream().map(GuideDtos.GuidePlace::branch).filter(Objects::nonNull).findFirst().orElse(null);
        String address = places.stream().map(GuideDtos.GuidePlace::address).filter(Objects::nonNull).findFirst().orElse(null);
        // 只从同一份证据取完整坐标，避免跨来源混用经纬度或坐标系。
        var place = places.stream().filter(p -> p.system() == CoordinateSystem.GCJ02 && p.lat() != null && p.lng() != null)
                .findFirst().orElse(places.get(0));
        var chosen = c.evidence().stream().filter(e -> e.id().equals(c.quoteId())).findFirst();
        var terms = chosen.map(GuideDtos.GuideEvidence::terms).orElse(null);
        String type = switch (c.category()) {
            case ATTRACTION -> TYPE_ATTRACTION;
            case HOTEL -> TYPE_HOTEL;
            case RESTAURANT -> TYPE_RESTAURANT;
        };
        Integer day = c.slot() == null ? null : c.slot().day();
        if (terms != null && terms.date() != null) {
            day = 1 + Math.toIntExact(ChronoUnit.DAYS.between(draft.getStartDate(), terms.date()));
        }
        if (TYPE_HOTEL.equals(type) && day == null) day = 1;
        var priority = c.slot() != null ? Priority.FIXED : c.required() ? Priority.REQUIRED : Priority.SELECTED;
        int duration = c.slot() != null ? minutes(c.slot()) : c.durationMinutes() != null ? c.durationMinutes()
                : TYPE_HOTEL.equals(type) ? 30 : TYPE_RESTAURANT.equals(type) ? 60 : 90;
        var cost = cost(c, terms, draft, input.kids(), rooms, type);
        if (cost != null && cost.compareTo(new BigDecimal("99999999.99")) > 0) cost = null;
        var evidence = c.evidence().stream().map(e -> e.sourceId() + "/" + e.id()).toList();
        return new PlanningCandidate(c.candidateId(), c.name(), type, place.city(), branch, address,
                place.lat() == null ? null : place.lat().doubleValue(), place.lng() == null ? null : place.lng().doubleValue(),
                place.system(), duration, day, c.slot(), priority, c.amount(), c.unit(), cost, c.manualPrice(),
                evidence, List.of(c.manualPrice() ? "手填估价" : "攻略候选"));
    }

    private static BigDecimal cost(Candidate item, GuideDtos.QuoteTerms terms, TripDraft draft, int kids, int rooms, String type) {
        if (item.amount() == null || item.unit() == null) return null;
        if (terms != null && terms.quantity() != null && item.unit() != Unit.TOTAL
                && terms.quantity() != (item.unit() == Unit.PERSON ? draft.getPartySize() : rooms)) return null;
        return switch (item.unit()) {
            case TOTAL -> item.amount();
            case ROOM_NIGHT -> TYPE_HOTEL.equals(type)
                    ? BudgetService.lodgingCost(item.amount(), draft.getDays(), draft.getPartySize(), rooms) : null;
            case PERSON -> {
                String audience = terms == null ? null : terms.audience();
                boolean samePrice = List.of("不限", "全部", "所有人", "成人儿童同价", "大小同价", "同价")
                        .contains(audience == null ? "" : audience);
                boolean adult = audience == null || audience.equals("成人") || audience.equals("成人票");
                yield samePrice || (kids == 0 && adult)
                        ? BudgetService.perPerson(item.amount(), draft.getPartySize()) : null;
            }
        };
    }

    private static int minutes(Slot slot) {
        return (int) Duration.between(LocalTime.parse(slot.start()), LocalTime.parse(slot.end())).toMinutes();
    }

    private static String key(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC).replaceAll("[\\s\\p{Z}]+", "").toLowerCase(Locale.ROOT);
    }
}
