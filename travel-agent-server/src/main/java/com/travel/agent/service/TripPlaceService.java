package com.travel.agent.service;

import com.travel.agent.dto.CityPlaceDtos;
import com.travel.agent.entity.TripCity;
import com.travel.agent.entity.TripPlace;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.ItineraryItemRepository;
import com.travel.agent.repository.TripCityRepository;
import com.travel.agent.repository.TripPhotoRepository;
import com.travel.agent.repository.TripPlaceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 行程地点：列表 / 新增 / 更新 / 删除。
 *
 * <p>归属校验统一走 {@link TripService#getOwned}；路径里没有 tripId 的更新/删除先按地点
 * 查出所属行程再校验，跨用户与不存在都返回 404。
 *
 * <p>删除地点会解绑行程项与照片上的 trip_place_id（Bulk UPDATE），地点行本身删除；
 * 解绑在同一个事务里，任何一步失败都不会留下悬空 id。
 */
@Service
@RequiredArgsConstructor
public class TripPlaceService {

    /** 允许落库的来源；其余值（含大小写混杂）一律归一成 manual */
    private static final Set<String> ALLOWED_SOURCES =
            Set.of(TripPlace.SOURCE_MANUAL, TripPlace.SOURCE_AMAP, TripPlace.SOURCE_AI);

    private final TripPlaceRepository placeRepository;
    private final TripCityRepository cityRepository;
    private final ItineraryItemRepository itineraryItemRepository;
    private final TripPhotoRepository tripPhotoRepository;
    private final TripService tripService;
    private final AmapDataService amapDataService;

    /**
     * 地点搜索：只读，不落库。关键词不足 2 字直接返回空数组（输入框每敲一个字都会问一次，
     * 「还没输够」不是错误）；无高德数据源时同样返回空数组，由前端提示手工添加。
     */
    public List<CityPlaceDtos.PlaceSuggestion> search(String q, String city, int limit) {
        String keyword = q == null ? "" : q.trim();
        if (keyword.length() < 2) {
            return List.of();
        }
        int max = Math.max(1, Math.min(limit, 20));
        return amapDataService.searchPoi(keyword, city, null, max).stream()
                .map(poi -> CityPlaceDtos.PlaceSuggestion.builder()
                        .poiId(poi.id())
                        .name(poi.name())
                        .address(poi.address())
                        .latitude(poi.lat())
                        .longitude(poi.lng())
                        .source(TripPlace.SOURCE_AMAP)
                        .build())
                .toList();
    }

    public List<CityPlaceDtos.TripPlaceResponse> list(Long tripId, Long cityId, Long userId) {
        tripService.getOwned(tripId, userId);
        List<TripPlace> places = cityId == null
                ? placeRepository.findByTripIdOrderByIdAsc(tripId)
                : placeRepository.findByTripIdAndTripCityIdOrderByIdAsc(tripId, cityId);
        return places.stream().map(CityPlaceDtos.TripPlaceResponse::from).toList();
    }

    @Transactional
    public CityPlaceDtos.TripPlaceResponse create(Long tripId, Long userId,
                                                  CityPlaceDtos.TripPlaceRequest request) {
        tripService.getOwned(tripId, userId);
        Long tripCityId = request.getTripCityId() == null
                ? null : requireCityOfTrip(tripId, request.getTripCityId()).getId();
        TripPlace place = TripPlace.builder()
                .tripId(tripId)
                .tripCityId(tripCityId)
                .poiId(trimToNull(request.getPoiId()))
                .name(requirePlaceName(request.getName()))
                .address(trimToNull(request.getAddress()))
                .latitude(request.getLatitude())
                .longitude(request.getLongitude())
                .source(normalizeSource(request.getSource()))
                .note(trimToNull(request.getNote()))
                .build();
        return CityPlaceDtos.TripPlaceResponse.from(placeRepository.save(place));
    }

    /** 只覆盖非 null 字段：不传的字段保持原值，latitude/longitude 传 0 是合法坐标 */
    @Transactional
    public CityPlaceDtos.TripPlaceResponse update(Long placeId, Long userId,
                                                  CityPlaceDtos.TripPlaceUpdateRequest request) {
        TripPlace place = requireOwnedPlace(placeId, userId);
        if (request.getTripCityId() != null) {
            place.setTripCityId(requireCityOfTrip(place.getTripId(), request.getTripCityId()).getId());
        }
        if (request.getName() != null) {
            place.setName(requirePlaceName(request.getName()));
        }
        if (request.getPoiId() != null) {
            place.setPoiId(trimToNull(request.getPoiId()));
        }
        if (request.getAddress() != null) {
            place.setAddress(trimToNull(request.getAddress()));
        }
        if (request.getLatitude() != null) {
            place.setLatitude(request.getLatitude());
        }
        if (request.getLongitude() != null) {
            place.setLongitude(request.getLongitude());
        }
        if (request.getNote() != null) {
            place.setNote(trimToNull(request.getNote()));
        }
        if (request.getSource() != null) {
            place.setSource(normalizeSource(request.getSource()));
        }
        return CityPlaceDtos.TripPlaceResponse.from(placeRepository.save(place));
    }

    @Transactional
    public void delete(Long placeId, Long userId) {
        TripPlace place = requireOwnedPlace(placeId, userId);
        itineraryItemRepository.clearTripPlaceId(place.getId());
        tripPhotoRepository.clearTripPlaceId(place.getId());
        placeRepository.delete(place);
    }

    private TripPlace requireOwnedPlace(Long placeId, Long userId) {
        TripPlace place = placeRepository.findById(placeId)
                .orElseThrow(() -> new BusinessException(404, "地点不存在或无权访问"));
        tripService.getOwned(place.getTripId(), userId);
        return place;
    }

    private TripCity requireCityOfTrip(Long tripId, Long cityId) {
        return cityRepository.findByIdAndTripId(cityId, tripId)
                .orElseThrow(() -> new BusinessException(404, "城市不存在或不属于该行程"));
    }

    private static String requirePlaceName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            throw new BusinessException(400, "地点名称不能为空");
        }
        return name;
    }

    /** 来源归一：null/空白 → manual；只接受 manual/amap/ai，其余（含脏值）都落到 manual */
    private static String normalizeSource(String raw) {
        if (raw == null || raw.isBlank()) {
            return TripPlace.SOURCE_MANUAL;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return ALLOWED_SOURCES.contains(normalized) ? normalized : TripPlace.SOURCE_MANUAL;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}