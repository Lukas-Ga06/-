package com.travel.agent.repository;

import com.travel.agent.entity.ItineraryItem;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ItineraryItemRepository extends JpaRepository<ItineraryItem, Long> {
    List<ItineraryItem> findByTripIdOrderByDayIndexAscStartTimeAsc(Long tripId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<ItineraryItem> findByTripIdOrderByIdAsc(Long tripId);

    /** 行程条目分页：单行程条目量受行程天数约束，这里用 DB limit 兜底响应体积 */
    List<ItineraryItem> findByTripId(Long tripId, Pageable pageable);

    void deleteByTripId(Long tripId);

    /** 删除地点时解绑行程项（条目保留）；调用方必须处于事务中 */
    @Modifying
    @Query("update ItineraryItem i set i.tripPlaceId = null where i.tripPlaceId = :tripPlaceId")
    int clearTripPlaceId(@Param("tripPlaceId") Long tripPlaceId);
}
