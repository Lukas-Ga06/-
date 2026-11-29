package com.travel.agent.controller;

import com.travel.agent.dto.ApiResponse;
import com.travel.agent.dto.FootprintDtos;
import com.travel.agent.entity.User;
import com.travel.agent.service.AuthService;
import com.travel.agent.service.FootprintService;
import com.travel.agent.util.Paging;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 足迹（P1-1）：手工 CRUD、行程项补记、足迹照片。
 *
 * <p>所有接口按登录用户隔离，归属校验在 {@link FootprintService}；路径里没有 tripId，
 * 因为足迹在删行程后仍然存在（tripId 只是可空关联）。
 */
@RestController
@RequiredArgsConstructor
public class FootprintController {

    private final FootprintService footprintService;
    private final AuthService authService;

    /** 列表：tripId / city 可选过滤，返回 data + pagination（limit 默认 20、上限 200） */
    @GetMapping("/api/footprints")
    public ApiResponse<List<FootprintDtos.FootprintResponse>> list(
            @RequestParam(required = false) Long tripId,
            @RequestParam(required = false) String city,
            @RequestParam(defaultValue = "" + Paging.DEFAULT_PAGE_LIMIT) int limit,
            @RequestParam(defaultValue = "0") int offset,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        int size = Paging.normalizeLimit(limit);
        int from = Paging.normalizeOffset(offset);
        var page = footprintService.list(user.getId(), tripId, city, from, size);
        return ApiResponse.ok(page.getContent(), Paging.meta(page.getTotalElements(), size, from));
    }

    @PostMapping("/api/footprints")
    public ApiResponse<FootprintDtos.FootprintResponse> create(
            @Valid @RequestBody FootprintDtos.FootprintRequest request, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.create(user.getId(), request));
    }

    @GetMapping("/api/footprints/{id}")
    public ApiResponse<FootprintDtos.FootprintResponse> get(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.get(id, user.getId()));
    }

    @PutMapping("/api/footprints/{id}")
    public ApiResponse<FootprintDtos.FootprintResponse> update(
            @PathVariable Long id,
            @Valid @RequestBody FootprintDtos.FootprintRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.update(id, user.getId(), request));
    }

    @DeleteMapping("/api/footprints/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        footprintService.delete(id, user.getId());
        return ApiResponse.ok(null);
    }

    /** 把一条行程项同步成足迹（幂等）：完成打卡会自动生成，这里用于历史行程补记 */
    @PostMapping("/api/footprints/from-itinerary/{itemId}")
    public ApiResponse<FootprintDtos.FootprintResponse> fromItinerary(
            @PathVariable Long itemId, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.createFromItinerary(user.getId(), itemId));
    }

    @PostMapping("/api/footprints/{id}/photos")
    public ApiResponse<FootprintDtos.FootprintPhotoResponse> uploadPhoto(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(FootprintDtos.FootprintPhotoResponse.from(
                footprintService.uploadPhoto(id, user.getId(), file)));
    }

    @GetMapping("/api/footprints/{id}/photos")
    public ApiResponse<List<FootprintDtos.FootprintPhotoResponse>> listPhotos(
            @PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(footprintService.listPhotos(id, user.getId()).stream()
                .map(FootprintDtos.FootprintPhotoResponse::from)
                .toList());
    }

    @DeleteMapping("/api/footprint-photos/{id}")
    public ApiResponse<Void> deletePhoto(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        footprintService.deletePhoto(id, user.getId());
        return ApiResponse.ok(null);
    }

    /** 原图：&lt;img&gt; 不能自定义请求头，可用 {@code ?ticket=}（media-read）兜底认证 */
    @GetMapping("/api/footprint-photos/{id}/raw")
    public ResponseEntity<Resource> rawPhoto(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        FootprintService.StoredPhoto stored = footprintService.fileFor(id, user.getId());
        return MediaRawResponse.of(stored.photo().getContentType(), stored.resource());
    }
}