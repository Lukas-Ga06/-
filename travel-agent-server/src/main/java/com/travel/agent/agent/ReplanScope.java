package com.travel.agent.agent;

import com.travel.agent.entity.ItineraryItem;
import com.travel.agent.entity.Trip;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

record ReplanScope(Trip trip, Integer day, int fromHour, int untilHour,
                   Set<String> keptTypes, List<Window> keptWindows, LocalDateTime now) {
    private static final Pattern DAY = Pattern.compile("第([一二三四五六七八九十]|[0-9]{1,3})天");
    private static final Pattern KEEP = Pattern.compile("保留|不要|别动|不变|不调整|不动|保持");
    private record Window(Integer day, int from, int until) {
        boolean includes(ItineraryItem item, LocalDate date) {
            return (day == null || day.equals(item.getDayIndex()))
                    && !item.getStartTime().isBefore(date.atStartOfDay().plusHours(from))
                    && !item.getEndTime().isAfter(date.atStartOfDay().plusHours(until));
        }

        boolean overlaps(ItineraryItem item, LocalDate date) {
            return (day == null || day.equals(item.getDayIndex()))
                    && item.getStartTime().isBefore(date.atStartOfDay().plusHours(until))
                    && date.atStartOfDay().plusHours(from).isBefore(item.getEndTime());
        }
    }

    static ReplanScope of(Trip trip, String message, Integer currentDay, LocalDateTime now) {
        boolean keepHotel = false;
        boolean keepTransport = false;
        Window target = new Window(currentDay, 0, 24);
        List<Window> kept = new ArrayList<>();
        for (String clause : message.split("[，,。；;！!？?]|但是|同时")) {
            boolean keeping = KEEP.matcher(clause).find();
            boolean hotel = MessageParser.mentions(clause, "酒店", "住宿");
            boolean transport = MessageParser.mentions(clause, "交通", "高铁", "火车", "航班", "机票");
            if (keeping && (hotel || transport)) {
                keepHotel |= hotel;
                keepTransport |= transport;
                continue;
            }
            Integer day = mentionedDay(trip, clause, now.toLocalDate());
            int from = 0;
            int until = 24;
            if (MessageParser.mentions(clause, "下午")) {
                from = 12;
                until = 18;
            } else if (MessageParser.mentions(clause, "上午", "早上")) {
                until = 12;
            } else if (MessageParser.mentions(clause, "晚上")) {
                from = 18;
            }
            if (day != null || from != 0 || until != 24) {
                if (day == null) {
                    day = currentDay;
                }
                Window window = new Window(day, from, until);
                if (keeping) {
                    kept.add(window);
                } else {
                    target = window;
                }
            }
        }
        Set<String> types = keepHotel && keepTransport ? Set.of(ItineraryItem.TYPE_HOTEL, ItineraryItem.TYPE_TRANSPORT)
                : keepHotel ? Set.of(ItineraryItem.TYPE_HOTEL)
                : keepTransport ? Set.of(ItineraryItem.TYPE_TRANSPORT) : Set.of();
        return new ReplanScope(trip, target.day(), target.from(), target.until(), types, List.copyOf(kept), now);
    }

    boolean valid() {
        return day == null || (day >= 1 && day <= trip.totalDays());
    }

    private static Integer mentionedDay(Trip trip, String clause, LocalDate today) {
        var ordinal = DAY.matcher(clause);
        if (ordinal.find()) {
            String number = ordinal.group(1);
            if (number.charAt(0) >= '0' && number.charAt(0) <= '9') {
                return number.chars().reduce(0, (day, digit) -> day * 10 + (digit - '0'));
            }
            return "一二三四五六七八九十".indexOf(number) + 1;
        }
        int offset = MessageParser.relativeDayOffset(clause);
        if (offset != MessageParser.NO_RELATIVE_DATE) {
            return Math.toIntExact(ChronoUnit.DAYS.between(trip.getStartDate(), today.plusDays(offset)) + 1);
        }
        MessageParser.DepartureDate date = MessageParser.extractDepartureDate(clause, today);
        return date.explicit() && date.date() != null
                ? Math.toIntExact(ChronoUnit.DAYS.between(trip.getStartDate(), date.date()) + 1)
                : null;
    }

    boolean canChange(ItineraryItem item) {
        return item.isPending() && contains(item);
    }

    boolean contains(ItineraryItem item) {
        if (!valid() || keptTypes.contains(item.getItemType()) || item.getStartTime() == null
                || item.getEndTime() == null || item.getStartTime().isBefore(now)
                || item.getDayIndex() == null || item.getDayIndex() < 1 || item.getDayIndex() > trip.totalDays()
                || (day != null && !day.equals(item.getDayIndex()))) {
            return false;
        }
        LocalDate date = trip.getStartDate().plusDays(item.getDayIndex() - 1L);
        return new Window(day, fromHour, untilHour).includes(item, date)
                && keptWindows.stream().noneMatch(window -> window.overlaps(item, date));
    }

    static boolean fits(ItineraryItem candidate, List<ItineraryItem> retained) {
        return retained.stream().noneMatch(item -> conflicts(candidate, item));
    }

    private static boolean conflicts(ItineraryItem candidate, ItineraryItem retained) {
        if (ItineraryItem.TYPE_HOTEL.equals(candidate.getItemType())
                && ItineraryItem.TYPE_HOTEL.equals(retained.getItemType())) {
            return true;
        }
        return candidate.getStartTime() != null && candidate.getEndTime() != null
                && retained.getStartTime() != null && retained.getEndTime() != null
                && candidate.getStartTime().isBefore(retained.getEndTime())
                && retained.getStartTime().isBefore(candidate.getEndTime());
    }
}
