package com.travel.agent.repository;

import com.travel.agent.entity.TripBudget;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TripBudgetRepository extends JpaRepository<TripBudget, Long> {

    List<TripBudget> findByTripIdOrderByIdAsc(Long tripId);

    void deleteByTripId(Long tripId);
}
