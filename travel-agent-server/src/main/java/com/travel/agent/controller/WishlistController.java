package com.travel.agent.controller;

import com.travel.agent.dto.ApiResponse;
import com.travel.agent.dto.FootprintDtos;
import com.travel.agent.dto.WishlistDtos;
import com.travel.agent.entity.User;
import com.travel.agent.service.AuthService;
import com.travel.agent.service.WishlistService;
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
 * 心愿单（V40）：CRUD + fulfill / archive 两个状态动作。
 *
 * <p>所有接口按登录用户隔离（归属校验在 {@link WishlistService}）；状态不接收客户端直接赋值，
 * 只能走 {@code fulfill}（生成手工足迹并回写）或 {@code archive}。
 */
@RestController
@RequiredArgsConstructor
public class WishlistController {

    private final WishlistService wishlistService;
    private final AuthService authService;

    @GetMapping("/api/wishlist")
    public ApiResponse<List<WishlistDtos.WishlistResponse>> list(
            @RequestParam(required = false) String status, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(wishlistService.list(user.getId(), status));
    }

    @PostMapping("/api/wishlist")
    public ApiResponse<WishlistDtos.WishlistResponse> create(
            @Valid @RequestBody WishlistDtos.WishlistRequest request, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(wishlistService.create(user.getId(), request));
    }

    @PutMapping("/api/wishlist/{id}")
    public ApiResponse<WishlistDtos.WishlistResponse> update(
            @PathVariable Long id,
            @Valid @RequestBody WishlistDtos.WishlistRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(wishlistService.update(id, user.getId(), request));
    }

    @DeleteMapping("/api/wishlist/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        wishlistService.delete(id, user.getId());
        return ApiResponse.ok(null);
    }

    /** 归档：只有 pending 可归档，其余 409 */
    @PostMapping("/api/wishlist/{id}/archive")
    public ApiResponse<WishlistDtos.WishlistResponse> archive(
            @PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(wishlistService.archive(id, user.getId()));
    }

    /**
     * 实现心愿：body 可省略（全部用心愿默认值）或带足迹字段覆盖；
     * 同一事务里生成手工足迹并回写 footprintId，重复调用 409。
     */
    @PostMapping("/api/wishlist/{id}/fulfill")
    public ApiResponse<WishlistDtos.WishlistResponse> fulfill(
            @PathVariable Long id,
            @Valid @RequestBody(required = false) FootprintDtos.FootprintRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(wishlistService.fulfill(id, user.getId(), request));
    }
}