package com.travel.agent.controller;

import com.travel.agent.dto.ApiResponse;
import com.travel.agent.dto.GuideDtos;
import com.travel.agent.service.AuthService;
import com.travel.agent.service.guide.GuidePreviewService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/travel-guides")
@RequiredArgsConstructor
public class TravelGuideController {
    private final GuidePreviewService guides;
    private final AuthService auth;

    @PostMapping("/preview")
    public ApiResponse<GuideDtos.Preview> preview(@Valid @RequestBody GuideDtos.PreviewRequest body,
                                                  Authentication authentication) {
        return ApiResponse.ok(guides.create(auth.requireUser(authentication.getName()).getId(), body));
    }

    @GetMapping("/{previewId}")
    public ApiResponse<GuideDtos.Preview> read(@PathVariable String previewId, Authentication authentication) {
        return ApiResponse.ok(guides.read(auth.requireUser(authentication.getName()).getId(), previewId));
    }

    @PostMapping("/{previewId}/resolve")
    public ApiResponse<GuideDtos.Preview> resolve(@PathVariable String previewId,
                                                  @Valid @RequestBody GuideDtos.Resolution body,
                                                  Authentication authentication) {
        return ApiResponse.ok(guides.resolve(auth.requireUser(authentication.getName()).getId(), previewId, body));
    }
}
