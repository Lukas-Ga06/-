package com.travel.agent.repository;

import com.travel.agent.entity.TripCity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface TripCityRepository extends JpaRepository<TripCity, Long> {

    List<TripCity> findByTripIdOrderBySortOrderAscIdAsc(Long tripId);

    Optional<TripCity> findByIdAndTripId(Long id, Long tripId);

    boolean existsByTripIdAndCityName(Long tripId, String cityName);

    boolean existsByTripIdAndCityNameAndIdNot(Long tripId, String cityName, Long id);

    /** 新增城市的默认顺序：该行程当前最大顺序 + 1（空行程从 1 开始） */
    @Query("select coalesce(max(c.sortOrder), 0) from TripCity c where c.tripId = :tripId")
    int findMaxSortOrder(@Param("tripId") Long tripId);

    void deleteByTripId(Long tripId);
}