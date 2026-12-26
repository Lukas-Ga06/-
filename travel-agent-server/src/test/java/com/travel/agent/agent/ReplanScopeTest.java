package com.travel.agent.agent;

import com.travel.agent.entity.ItineraryItem;
import com.travel.agent.entity.Trip;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReplanScopeTest {
    private final LocalDateTime now = LocalDateTime.of(2026, 12, 26, 10, 0);
    private final Trip trip = Trip.builder().startDate(now.toLocalDate())
            .endDate(now.toLocalDate().plusDays(2)).build();

    @Test
    void restrictsAdjustmentToRequestedWindowAndKeepsHotel() {
        ReplanScope scope = ReplanScope.of(trip, "只调整第二天下午，酒店不要变", null, now);
        assertThat(scope.canChange(item(1, 14, 15, ItineraryItem.TYPE_ATTRACTION, null))).isFalse();
        assertThat(scope.canChange(item(2, 11, 13, ItineraryItem.TYPE_ATTRACTION, null))).isFalse();
        assertThat(scope.canChange(item(2, 14, 15, ItineraryItem.TYPE_HOTEL, null))).isFalse();
        assertThat(scope.canChange(item(2, 14, 15, ItineraryItem.TYPE_ATTRACTION, null))).isTrue();
    }

    @Test
    void keepsRequestedMorningAndRejectsAlreadyElapsedTime() {
        ReplanScope scope = ReplanScope.of(trip, "重新规划，保留明天上午的行程", null, now);
        assertThat(scope.canChange(item(1, 9, 10, ItineraryItem.TYPE_ATTRACTION, null))).isFalse();
        assertThat(scope.canChange(item(2, 10, 11, ItineraryItem.TYPE_ATTRACTION, null))).isFalse();
        assertThat(scope.canChange(item(2, 12, 13, ItineraryItem.TYPE_ATTRACTION, null))).isTrue();
    }

    @Test
    void rejectsConflictsButAllowsAdjacentItems() {
        ItineraryItem running = item(1, 11, 13, ItineraryItem.TYPE_ATTRACTION, ItineraryItem.STATUS_IN_PROGRESS);
        assertThat(ReplanScope.fits(item(1, 12, 14, ItineraryItem.TYPE_ATTRACTION, null), List.of(running))).isFalse();
        assertThat(ReplanScope.fits(item(1, 13, 14, ItineraryItem.TYPE_ATTRACTION, null), List.of(running))).isTrue();
    }

    @Test
    void parsesNumericDaysWithoutAcceptingOutOfRangeValues() {
        ReplanScope third = ReplanScope.of(trip, "调整第003天", null, now);
        assertThat(third.day()).isEqualTo(3);
        assertThat(third.valid()).isTrue();
        assertThat(ReplanScope.of(trip, "调整第999天", null, now).valid()).isFalse();
        assertThat(ReplanScope.of(trip, "调整第0天", null, now).valid()).isFalse();
    }

    private ItineraryItem item(int day, int start, int end, String type, String status) {
        var date = trip.getStartDate().plusDays(day - 1L);
        return ItineraryItem.builder().dayIndex(day).startTime(date.atTime(start, 0))
                .endTime(date.atTime(end, 0)).itemType(type).status(status).build();
    }
}
