package com.travel.agent.service;

import com.travel.agent.dto.CityPlaceDtos;
import com.travel.agent.entity.Trip;
import com.travel.agent.entity.TripCity;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.TripCityRepository;
import com.travel.agent.repository.TripPlaceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 行程城市：列表 / 新增 / 整体排序 / 更新 / 删除。
 *
 * <p>归属校验统一走 {@link TripService#getOwned}：跨用户与不存在都返回 404，不泄露是否存在。
 * 删除城市只解绑其下地点的 trip_city_id，地点本身保留（行程项/照片对地点的引用仍然有效）。
 */
@Service
@RequiredArgsConstructor
public class TripCityService {

    private final TripCityRepository cityRepository;
    private final TripPlaceRepository placeRepository;
    private final TripService tripService;

    public List<CityPlaceDtos.TripCityResponse> list(Long tripId, Long userId) {
        tripService.getOwned(tripId, userId);
        return cityRepository.findByTripIdOrderBySortOrderAscIdAsc(tripId).stream()
                .map(CityPlaceDtos.TripCityResponse::from)
                .toList();
    }

    @Transactional
    public CityPlaceDtos.TripCityResponse create(Long tripId, Long userId, CityPlaceDtos.TripCityRequest request) {
        Trip trip = tripService.getOwned(tripId, userId);
        String cityName = requireCityName(request.getCityName());
        if (cityRepository.existsByTripIdAndCityName(tripId, cityName)) {
            throw new BusinessException(409, "该城市已存在");
        }
        requireDaysWithinTrip(trip, request.getStartDay(), request.getEndDay());
        int sortOrder = request.getSortOrder() == null
                ? cityRepository.findMaxSortOrder(tripId) + 1 : request.getSortOrder();
        TripCity city = TripCity.builder()
                .tripId(tripId)
                .cityName(cityName)
                .cityCode(trimToNull(request.getCityCode()))
                .sortOrder(sortOrder)
                .startDay(request.getStartDay())
                .endDay(request.getEndDay())
                .source(TripCity.SOURCE_MANUAL)
                .build();
        return CityPlaceDtos.TripCityResponse.from(cityRepository.save(city));
    }

    /**
     * 整体排序：请求数组必须恰好是该行程的全部城市（数量、集合都一致），按数组顺序写 1..N。
     * 只接受全量顺序而不是「挪一个 id」——局部重排的语义依赖调用方当前看到的旧顺序，
     * 两个标签页并发时会把顺序改乱；全量覆盖天然幂等。
     */
    @Transactional
    public List<CityPlaceDtos.TripCityResponse> reorder(Long tripId, Long userId,
                                                        CityPlaceDtos.CityOrderRequest request) {
        tripService.getOwned(tripId, userId);
        List<TripCity> existing = cityRepository.findByTripIdOrderBySortOrderAscIdAsc(tripId);
        List<Long> requested = request.getCityIds();
        Set<Long> requestedIds = new HashSet<>(requested);
        Set<Long> existingIds = new HashSet<>();
        for (TripCity city : existing) {
            existingIds.add(city.getId());
        }
        if (requestedIds.size() != requested.size() || !requestedIds.equals(existingIds)) {
            throw new BusinessException(400, "排序列表必须恰好包含该行程的全部城市");
        }
        Map<Long, TripCity> byId = new HashMap<>();
        for (TripCity city : existing) {
            byId.put(city.getId(), city);
        }
        List<TripCity> ordered = new ArrayList<>(requested.size());
        for (int i = 0; i < requested.size(); i++) {
            TripCity city = byId.get(requested.get(i));
            city.setSortOrder(i + 1);
            ordered.add(city);
        }
        cityRepository.saveAll(ordered);
        return ordered.stream().map(CityPlaceDtos.TripCityResponse::from).toList();
    }

    @Transactional
    public CityPlaceDtos.TripCityResponse update(Long tripId, Long cityId, Long userId,
                                                 CityPlaceDtos.TripCityRequest request) {
        Trip trip = tripService.getOwned(tripId, userId);
        TripCity city = requireCity(tripId, cityId);
        String cityName = requireCityName(request.getCityName());
        if (!cityName.equals(city.getCityName())
                && cityRepository.existsByTripIdAndCityNameAndIdNot(tripId, cityName, cityId)) {
            throw new BusinessException(409, "该城市已存在");
        }
        // 更新时按「请求值 + 现有值」合并后再校验：只改 startDay 也要和原有 endDay 对得上
        Integer startDay = request.getStartDay() == null ? city.getStartDay() : request.getStartDay();
        Integer endDay = request.getEndDay() == null ? city.getEndDay() : request.getEndDay();
        requireDaysWithinTrip(trip, startDay, endDay);
        city.setCityName(cityName);
        if (request.getCityCode() != null) {
            city.setCityCode(trimToNull(request.getCityCode()));
        }
        if (request.getSortOrder() != null) {
            city.setSortOrder(request.getSortOrder());
        }
        city.setStartDay(startDay);
        city.setEndDay(endDay);
        return CityPlaceDtos.TripCityResponse.from(cityRepository.save(city));
    }

    @Transactional
    public void delete(Long tripId, Long cityId, Long userId) {
        tripService.getOwned(tripId, userId);
        TripCity city = requireCity(tripId, cityId);
        placeRepository.clearCityBinding(city.getId());
        cityRepository.delete(city);
    }

    private TripCity requireCity(Long tripId, Long cityId) {
        return cityRepository.findByIdAndTripId(cityId, tripId)
                .orElseThrow(() -> new BusinessException(404, "城市不存在或无权访问"));
    }

    private static String requireCityName(String raw) {
        String cityName = raw == null ? "" : raw.trim();
        if (cityName.isEmpty()) {
            throw new BusinessException(400, "城市名不能为空");
        }
        return cityName;
    }

    /** 城市停留区间必须落在行程天数内（1-based，含首尾），且开始不晚于结束 */
    private static void requireDaysWithinTrip(Trip trip, Integer startDay, Integer endDay) {
        int totalDays = trip.totalDays();
        if (startDay != null && (startDay < 1 || startDay > totalDays)) {
            throw new BusinessException(400, "开始天必须在 1 到 " + totalDays + " 之间");
        }
        if (endDay != null && (endDay < 1 || endDay > totalDays)) {
            throw new BusinessException(400, "结束天必须在 1 到 " + totalDays + " 之间");
        }
        if (startDay != null && endDay != null && startDay > endDay) {
            throw new BusinessException(400, "开始天不能晚于结束天");
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}