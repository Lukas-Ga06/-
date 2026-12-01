package com.travel.agent.controller;

import com.travel.agent.service.AuthService;
import com.travel.agent.service.ProfileService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户公开资料读取（V41）。
 *
 * <p>头像按 id 读：任意已登录（或带 media-read 票据）的用户都能看别人的头像，头像属于公开资料；
 * 用户不存在 / 没设置头像 / 文件缺失一律 404。响应头与旅行照片共用 {@link MediaRawResponse}
 * （nosniff + CSP + 不缓存），避免把图片地址当页面打开时执行任何脚本。
 */
@RestController
@RequiredArgsConstructor
public class UserController {

    private final ProfileService profileService;
    private final AuthService authService;

    @GetMapping("/api/users/{id}/avatar/raw")
    public ResponseEntity<Resource> avatar(@PathVariable Long id, Authentication authentication) {
        // 登录态 / 票据校验：未认证在安全链就被拦下；这里再确认一次用户存在
        authService.requireUser(authentication.getName());
        ProfileService.StoredAvatar avatar = profileService.avatar(id);
        return MediaRawResponse.of(avatar.contentType(), avatar.resource());
    }
}