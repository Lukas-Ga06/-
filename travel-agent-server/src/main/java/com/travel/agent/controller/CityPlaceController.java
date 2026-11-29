package com.travel.agent.controller;

import com.travel.agent.dto.ApiResponse;
import com.travel.agent.dto.CityPlaceDtos;
import com.travel.agent.entity.User;
import com.travel.agent.service.AuthService;
import com.travel.agent.service.TripCityService;
import com.travel.agent.service.TripPlaceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 行程城市与地点（P0-2）。
 *
 * <p>路径刻意不放在类级 {@code @RequestMapping}：城市挂在行程下，地点更新/删除按地点 id
 * 直接定位（服务端再从地点反查所属行程做归属校验），与既有的行程/照片控制器风格一致。
 */
@RestController
@RequiredArgsConstructor
public class CityPlaceController {

    private final TripCityService tripCityService;
    private final TripPlaceService tripPlaceService;
    private final AuthService authService;

    @GetMapping("/api/trips/{id}/cities")
    public ApiResponse<List<CityPlaceDtos.TripCityResponse>> listCities(@PathVariable Long id,
                                                                        Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(tripCityService.list(id, user.getId()));
    }

    @PostMapping("/api/trips/{id}/cities")
    public ApiResponse<CityPlaceDtos.TripCityResponse> createCity(
            @PathVariable Long id,
            @Valid @RequestBody CityPlaceDtos.TripCityRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(tripCityService.create(id, user.getId(), request));
    }

    /** 全量顺序：cityIds 必须恰好覆盖该行程的全部城市，按数组顺序写 1..N */
    @PutMapping("/api/trips/{id}/cities/order")
    public ApiResponse<List<CityPlaceDtos.TripCityResponse>> reorderCities(
            @PathVariable Long id,
            @Valid @RequestBody CityPlaceDtos.CityOrderRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(tripCityService.reorder(id, user.getId(), request));
    }

    @PutMapping("/api/trips/{id}/cities/{cityId}")
    public ApiResponse<CityPlaceDtos.TripCityResponse> updateCity(
            @PathVariable Long id,
            @PathVariable Long cityId,
            @Valid @RequestBody CityPlaceDtos.TripCityRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(tripCityService.update(id, cityId, user.getId(), request));
    }

    @DeleteMapping("/api/trips/{id}/cities/{cityId}")
    public ApiResponse<Void> deleteCity(@PathVariable Long id, @PathVariable Long cityId,
                                        Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        tripCityService.delete(id, cityId, user.getId());
        return ApiResponse.ok(null);
    }

    /** 地点搜索：高德 POI 候选；无数据源时返回空数组，不报错 */
    @GetMapping("/api/places/search")
    public ApiResponse<List<CityPlaceDtos.PlaceSuggestion>> searchPlaces(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String city,
            @RequestParam(defaultValue = "10") int limit) {
        return ApiResponse.ok(tripPlaceService.search(q, city, limit));
    }

    @GetMapping("/api/trips/{id}/places")
    public ApiResponse<List<CityPlaceDtos.TripPlaceResponse>> listPlaces(
            @PathVariable Long id,
            @RequestParam(required = false) Long cityId,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(tripPlaceService.list(id, cityId, user.getId()));
    }

    @PostMapping("/api/trips/{id}/places")
    public ApiResponse<CityPlaceDtos.TripPlaceResponse> createPlace(
            @PathVariable Long id,
            @Valid @RequestBody CityPlaceDtos.TripPlaceRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(tripPlaceService.create(id, user.getId(), request));
    }

    @PutMapping("/api/places/{id}")
    public ApiResponse<CityPlaceDtos.TripPlaceResponse> updatePlace(
            @PathVariable Long id,
            @Valid @RequestBody CityPlaceDtos.TripPlaceUpdateRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(tripPlaceService.update(id, user.getId(), request));
    }

    @DeleteMapping("/api/places/{id}")
    public ApiResponse<Void> deletePlace(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        tripPlaceService.delete(id, user.getId());
        return ApiResponse.ok(null);
    }
}