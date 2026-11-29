package com.travel.agent.repository;

import com.travel.agent.entity.TravelDiary;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface TravelDiaryRepository extends JpaRepository<TravelDiary, Long> {

    /** 全部日记：内容日期倒序（同日期按 id 倒序，保证分页稳定） */
    Page<TravelDiary> findByUserIdOrderByDiaryDateDescIdDesc(Long userId, Pageable pageable);

    Page<TravelDiary> findByUserIdAndTripIdOrderByDiaryDateDescIdDesc(
            Long userId, Long tripId, Pageable pageable);

    Page<TravelDiary> findByUserIdAndFootprintIdOrderByDiaryDateDescIdDesc(
            Long userId, Long footprintId, Pageable pageable);

    Page<TravelDiary> findByUserIdAndTripIdAndFootprintIdOrderByDiaryDateDescIdDesc(
            Long userId, Long tripId, Long footprintId, Pageable pageable);

    Optional<TravelDiary> findByIdAndUserId(Long id, Long userId);

    /** 删除行程时解绑日记（正文保留）：trip_id 置空，避免指向已删行程 */
    @Modifying
    @Query("update TravelDiary d set d.tripId = null where d.tripId = :tripId")
    int clearTripId(@Param("tripId") Long tripId);

    /** 删除足迹时解绑日记（正文保留）：footprint_id 置空 */
    @Modifying
    @Query("update TravelDiary d set d.footprintId = null where d.footprintId = :footprintId")
    int clearFootprintId(@Param("footprintId") Long footprintId);

    /** 账号注销：按 user_id 删除全部日记行 */
    void deleteByUserId(Long userId);
}