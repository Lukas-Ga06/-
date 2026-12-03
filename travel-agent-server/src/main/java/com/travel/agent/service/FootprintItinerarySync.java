package com.travel.agent.service;

import com.travel.agent.entity.Footprint;
import com.travel.agent.entity.ItineraryItem;
import com.travel.agent.entity.Trip;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.repository.TripRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 行程项 → 自动足迹的同步（P1-1），由状态推进与手工「同步成足迹」两条路径共用。
 *
 * <p>为什么是独立的协作类而不是 {@link FootprintService} 的方法：
 * {@code FootprintService} 需要 {@code TripService.getOwned} 校验行程归属，而 {@code TripService}
 * 已经依赖 {@link ItineraryService}；若 {@code ItineraryService} 再直接依赖 {@code FootprintService}，
 * 构造链就成环（TripService → ItineraryService → FootprintService → TripService）。这里只依赖
 * {@link FootprintRepository}，是纯粹的「同一事务内的数据同步」，两个调用方共用同一份 upsert/撤销规则。
 *
 * <p>口径：只有真的到访才写足迹（{@code visitedAt} 为空时视为「现在到访」，由 from-itinerary 显式触发）；
 * 计划中的地点不会被推断成到访。
 *
 * <p>V38 扩展字段：{@code province} 只在为空时按 {@link CityProvinceResolver} 的城市白名单补，
 * 用户填过（或手工改过）的省份永远优先，重新同步不会覆盖；{@code district} / {@code stayDays} /
 * {@code transportMode} / {@code perCapitaCost} 不动，留给用户手工补记。{@code companions}
 * （{@code trip.partySize - 1}，不含本人；partySize 为空时保持 null）与 cityName / placeName
 * 一样属于「行程声明的快照」，再次同步会按当前 partySize 重算。
 */
@Service
@RequiredArgsConstructor
public class FootprintItinerarySync {

    private final FootprintRepository footprintRepository;
    private final TripRepository tripRepository;
    private final CityProvinceResolver cityProvinceResolver;

    /**
     * 完成行程项 → 生成或更新自动足迹。按 {@code (userId, itineraryItemId)} 唯一键幂等：
     * 重复打卡只更新到访时间与快照字段，不会产生第二条。
     */
    public Footprint upsertFromItinerary(Trip trip, ItineraryItem item) {
        if (trip == null || item == null || item.getId() == null || trip.getUserId() == null) {
            return null;
        }
        LocalDateTime visitedAt = item.getVisitedAt() == null ? LocalDateTime.now() : item.getVisitedAt();
        Footprint footprint = footprintRepository
                .findFirstByUserIdAndItineraryItemId(trip.getUserId(), item.getId())
                .orElseGet(() -> Footprint.builder()
                        .userId(trip.getUserId())
                        .itineraryItemId(item.getId())
                        .source(Footprint.SOURCE_ITINERARY)
                        .build());
        footprint.setTripId(trip.getId());
        footprint.setCityName(truncate(trip.getDestination(), 100));
        // 只补空着的 province：用户补录的值优先，重新同步不能把「用户选的省」换成白名单猜测
        if (footprint.getProvince() == null || footprint.getProvince().isBlank()) {
            footprint.setProvince(cityProvinceResolver.resolve(trip.getDestination()));
        }
        footprint.setPlaceName(truncate(item.getTitle(), 200));
        footprint.setLatitude(item.getLatitude());
        footprint.setLongitude(item.getLongitude());
        footprint.setVisitedAt(visitedAt);
        // 同行人数不含本人：partySize=1 的独自出行写 0（0 是合法值，不能被当成「未填」跳过）
        footprint.setCompanions(trip.getPartySize() == null ? null : Math.max(trip.getPartySize() - 1, 0));
        return footprintRepository.save(footprint);
    }

    /** 状态回退（PENDING / IN_PROGRESS / SKIPPED）→ 只删自动足迹；手工足迹（source=manual）不动 */
    public long deleteAutoFromItinerary(Trip trip, ItineraryItem item) {
        if (trip == null || item == null || item.getId() == null || trip.getUserId() == null) {
            return 0;
        }
        return footprintRepository.deleteByUserIdAndItineraryItemIdAndSource(
                trip.getUserId(), item.getId(), Footprint.SOURCE_ITINERARY);
    }

    /**
     * 撤销/整表替换后的对账：把该行程的自动足迹收敛到「当前仍是 COMPLETED 且真的有 visitedAt」的条目。
     *
     * <p>为什么不能只靠 updateStatus：撤销链走 {@code ItineraryService.replaceAll}，它会直接
     * 重写整张行程表（删除/重建条目），不经过逐条状态接口。若不在同一事务里做一次对账，
     * 「撤销完成」后自动足迹会留下来，出现「已取消完成但足迹还在」。
     */
    public void reconcileTrip(Long tripId, List<ItineraryItem> currentItems) {
        if (tripId == null || currentItems == null) {
            return;
        }
        Trip trip = tripRepository.findById(tripId).orElse(null);
        if (trip == null || trip.getUserId() == null) {
            return;
        }
        Set<Long> completedIds = new HashSet<>();
        for (ItineraryItem item : currentItems) {
            if (item.getId() != null
                    && ItineraryItem.STATUS_COMPLETED.equals(item.getStatus())
                    && item.getVisitedAt() != null) {
                completedIds.add(item.getId());
            }
        }
        for (Footprint footprint : footprintRepository.findByTripIdAndSource(
                tripId, Footprint.SOURCE_ITINERARY)) {
            if (footprint.getItineraryItemId() == null
                    || !completedIds.contains(footprint.getItineraryItemId())) {
                footprintRepository.delete(footprint);
            }
        }
        for (ItineraryItem item : currentItems) {
            if (item.getId() != null && completedIds.contains(item.getId())) {
                upsertFromItinerary(trip, item);
            }
        }
    }

    private static String truncate(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }
}