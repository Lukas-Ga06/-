package com.travel.agent.repository;

import com.travel.agent.entity.Footprint;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface FootprintRepository extends JpaRepository<Footprint, Long> {

    /** 全部足迹：到访时间倒序（同时间按 id 倒序，保证分页稳定） */
    Page<Footprint> findByUserIdOrderByVisitedAtDescIdDesc(Long userId, Pageable pageable);

    Page<Footprint> findByUserIdAndTripIdOrderByVisitedAtDescIdDesc(
            Long userId, Long tripId, Pageable pageable);

    Page<Footprint> findByUserIdAndCityNameOrderByVisitedAtDescIdDesc(
            Long userId, String cityName, Pageable pageable);

    Page<Footprint> findByUserIdAndTripIdAndCityNameOrderByVisitedAtDescIdDesc(
            Long userId, Long tripId, String cityName, Pageable pageable);

    Optional<Footprint> findByIdAndUserId(Long id, Long userId);

    /** 自动同步的幂等入口：同一用户同一行程项至多一条 */
    Optional<Footprint> findFirstByUserIdAndItineraryItemId(Long userId, Long itineraryItemId);

    List<Footprint> findByUserIdAndItineraryItemId(Long userId, Long itineraryItemId);

    /** 只删自动足迹；手工足迹（source=manual）即使带了 itinerary_item_id 也不动 */
    long deleteByUserIdAndItineraryItemIdAndSource(Long userId, Long itineraryItemId, String source);

    /** 撤销链 reconcile：某行程当前全部自动足迹 */
    List<Footprint> findByTripIdAndSource(Long tripId, String source);

    /** 删除行程时解绑足迹（足迹保留）：trip_id 置空，避免指向已删行程 */
    @Modifying
    @Query("update Footprint f set f.tripId = null where f.tripId = :tripId")
    int clearTripId(@Param("tripId") Long tripId);

    /** 账号注销：按 user_id 删除该用户全部足迹行 */
    void deleteByUserId(Long userId);
}