package com.travel.agent.service;

import com.travel.agent.dto.FootprintDtos;
import com.travel.agent.entity.Footprint;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.util.GeoUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 足迹统计（M3）：一次聚合出统计页与地图共用的维度。
 *
 * <p>为什么在服务层聚合而不是写一条大 SQL：单用户足迹量级很小（演示数据 60 条），而口径
 * （里程按到访顺序相邻点累加、缺坐标跳过并计数、花费按人均 × 人数估算）用 Java 表达更直白，
 * 也避免 H2/MySQL 在窗口函数与排序规则上的差异。里程与花费都是**估算**，不是道路距离/记账。
 */
@Service
@RequiredArgsConstructor
public class FootprintStatsService {

    private static final String UNSET_TRANSPORT = "unset";

    private final FootprintRepository footprintRepository;

    public FootprintDtos.FootprintStatsResponse stats(Long userId) {
        List<Footprint> rows = footprintRepository.findByUserIdOrderByVisitedAtAscIdAsc(userId);

        Set<String> cities = new HashSet<>();
        Set<String> provinces = new HashSet<>();
        long excluded = 0;
        double mileageKm = 0;
        Double previousLat = null;
        Double previousLng = null;

        Map<String, ProvinceAgg> provinceAgg = new LinkedHashMap<>();
        Map<Integer, YearAgg> yearAgg = new LinkedHashMap<>();
        Map<String, Long> transportAgg = new LinkedHashMap<>();

        for (Footprint footprint : rows) {
            String city = trimToNull(footprint.getCityName());
            if (city != null) {
                cities.add(city);
            }
            String province = trimToNull(footprint.getProvince());
            if (province != null) {
                provinces.add(province);
            }

            // 里程：只累加相邻两个有坐标的点；缺坐标的足迹跳过、不清空上一个有效点
            if (footprint.getLatitude() == null || footprint.getLongitude() == null) {
                excluded++;
            } else {
                if (previousLat != null && previousLng != null) {
                    mileageKm += GeoUtils.haversineKm(previousLat, previousLng,
                            footprint.getLatitude(), footprint.getLongitude());
                }
                previousLat = footprint.getLatitude();
                previousLng = footprint.getLongitude();
            }

            if (province != null) {
                ProvinceAgg agg = provinceAgg.computeIfAbsent(province, key -> new ProvinceAgg());
                agg.footprintCount++;
                if (city != null) {
                    agg.cities.add(city);
                }
            }

            int year = footprint.getVisitedAt().getYear();
            YearAgg yearStat = yearAgg.computeIfAbsent(year, key -> new YearAgg());
            yearStat.footprintCount++;
            if (footprint.getPerCapitaCost() == null) {
                yearStat.missingCostCount++;
            } else {
                int people = (footprint.getCompanions() == null ? 0 : footprint.getCompanions()) + 1;
                yearStat.cost = yearStat.cost.add(
                        footprint.getPerCapitaCost().multiply(BigDecimal.valueOf(people)));
            }

            String mode = trimToNull(footprint.getTransportMode());
            transportAgg.merge(mode == null ? UNSET_TRANSPORT : mode, 1L, Long::sum);
        }

        BigDecimal totalCost = BigDecimal.ZERO;
        long missingCostCount = 0;
        List<FootprintDtos.YearStat> byYear = new ArrayList<>();
        for (Map.Entry<Integer, YearAgg> entry : yearAgg.entrySet()) {
            BigDecimal cost = entry.getValue().cost.setScale(2, RoundingMode.HALF_UP);
            totalCost = totalCost.add(cost);
            missingCostCount += entry.getValue().missingCostCount;
            byYear.add(FootprintDtos.YearStat.builder()
                    .year(entry.getKey())
                    .footprintCount(entry.getValue().footprintCount)
                    .cost(cost)
                    .missingCostCount(entry.getValue().missingCostCount)
                    .build());
        }
        byYear.sort(Comparator.comparingInt(FootprintDtos.YearStat::getYear).reversed());

        List<FootprintDtos.ProvinceStat> byProvince = provinceAgg.entrySet().stream()
                .map(entry -> FootprintDtos.ProvinceStat.builder()
                        .province(entry.getKey())
                        .footprintCount(entry.getValue().footprintCount)
                        .cityCount(entry.getValue().cities.size())
                        .build())
                .sorted(Comparator.comparingLong(FootprintDtos.ProvinceStat::getFootprintCount)
                        .reversed()
                        .thenComparing(FootprintDtos.ProvinceStat::getProvince))
                .toList();

        List<FootprintDtos.TransportStat> byTransport = transportAgg.entrySet().stream()
                .map(entry -> FootprintDtos.TransportStat.builder()
                        .transportMode(entry.getKey())
                        .count(entry.getValue())
                        .build())
                .sorted(Comparator.comparingLong(FootprintDtos.TransportStat::getCount)
                        .reversed()
                        .thenComparing(FootprintDtos.TransportStat::getTransportMode))
                .toList();

        return FootprintDtos.FootprintStatsResponse.builder()
                .footprintCount(rows.size())
                .cityCount(cities.size())
                .provinceCount(provinces.size())
                .excludedCount(excluded)
                .totalMileageKm(Math.round(mileageKm * 10) / 10.0)
                .totalCost(totalCost.setScale(2, RoundingMode.HALF_UP))
                .missingCostCount(missingCostCount)
                .byProvince(byProvince)
                .byYear(byYear)
                .byTransport(byTransport)
                .build();
    }

    private static final class ProvinceAgg {
        private long footprintCount;
        private final Set<String> cities = new HashSet<>();
    }

    private static final class YearAgg {
        private long footprintCount;
        private BigDecimal cost = BigDecimal.ZERO;
        private long missingCostCount;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}