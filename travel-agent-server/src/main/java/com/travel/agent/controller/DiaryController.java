package com.travel.agent.controller;

import com.travel.agent.dto.ApiResponse;
import com.travel.agent.dto.DiaryDtos;
import com.travel.agent.entity.User;
import com.travel.agent.service.AuthService;
import com.travel.agent.service.TravelDiaryService;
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
 * 旅行日记（P1-1）：按日期的正文 CRUD 与日记照片。
 *
 * <p>归属与解绑语义见 {@link TravelDiaryService}：删行程 / 删足迹只清关联列，正文永远保留。
 */
@RestController
@RequiredArgsConstructor
public class DiaryController {

    private final TravelDiaryService diaryService;
    private final AuthService authService;

    /** 列表：tripId / footprintId 可选过滤，返回 data + pagination（limit 默认 20、上限 200） */
    @GetMapping("/api/diaries")
    public ApiResponse<List<DiaryDtos.TravelDiaryResponse>> list(
            @RequestParam(required = false) Long tripId,
            @RequestParam(required = false) Long footprintId,
            @RequestParam(defaultValue = "" + Paging.DEFAULT_PAGE_LIMIT) int limit,
            @RequestParam(defaultValue = "0") int offset,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        int size = Paging.normalizeLimit(limit);
        int from = Paging.normalizeOffset(offset);
        var page = diaryService.list(user.getId(), tripId, footprintId, from, size);
        return ApiResponse.ok(page.getContent(), Paging.meta(page.getTotalElements(), size, from));
    }

    @PostMapping("/api/diaries")
    public ApiResponse<DiaryDtos.TravelDiaryResponse> create(
            @Valid @RequestBody DiaryDtos.TravelDiaryRequest request, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(diaryService.create(user.getId(), request));
    }

    @PutMapping("/api/diaries/{id}")
    public ApiResponse<DiaryDtos.TravelDiaryResponse> update(
            @PathVariable Long id,
            @Valid @RequestBody DiaryDtos.TravelDiaryRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(diaryService.update(id, user.getId(), request));
    }

    @DeleteMapping("/api/diaries/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        diaryService.delete(id, user.getId());
        return ApiResponse.ok(null);
    }

    @PostMapping("/api/diaries/{id}/photos")
    public ApiResponse<DiaryDtos.DiaryPhotoResponse> uploadPhoto(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(DiaryDtos.DiaryPhotoResponse.from(
                diaryService.uploadPhoto(id, user.getId(), file)));
    }

    @GetMapping("/api/diaries/{id}/photos")
    public ApiResponse<List<DiaryDtos.DiaryPhotoResponse>> listPhotos(
            @PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(diaryService.listPhotos(id, user.getId()).stream()
                .map(DiaryDtos.DiaryPhotoResponse::from)
                .toList());
    }

    @DeleteMapping("/api/diary-photos/{id}")
    public ApiResponse<Void> deletePhoto(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        diaryService.deletePhoto(id, user.getId());
        return ApiResponse.ok(null);
    }

    /** 原图：&lt;img&gt; 不能自定义请求头，可用 {@code ?ticket=}（media-read）兜底认证 */
    @GetMapping("/api/diary-photos/{id}/raw")
    public ResponseEntity<Resource> rawPhoto(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        TravelDiaryService.StoredPhoto stored = diaryService.fileFor(id, user.getId());
        return MediaRawResponse.of(stored.photo().getContentType(), stored.resource());
    }
}