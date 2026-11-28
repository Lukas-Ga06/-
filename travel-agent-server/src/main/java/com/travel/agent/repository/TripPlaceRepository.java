package com.travel.agent.repository;

import com.travel.agent.entity.TripPlace;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface TripPlaceRepository extends JpaRepository<TripPlace, Long> {

    List<TripPlace> findByTripIdOrderByIdAsc(Long tripId);

    List<TripPlace> findByTripIdAndTripCityIdOrderByIdAsc(Long tripId, Long tripCityId);

    Optional<TripPlace> findByIdAndTripId(Long id, Long tripId);

    void deleteByTripId(Long tripId);

    long countByTripCityId(Long tripCityId);

    /** 删除城市时解绑其下地点（地点保留，只把 trip_city_id 置空）；调用方必须处于事务中 */
    @Modifying
    @Query("update TripPlace p set p.tripCityId = null where p.tripCityId = :tripCityId")
    int clearCityBinding(@Param("tripCityId") Long tripCityId);
}