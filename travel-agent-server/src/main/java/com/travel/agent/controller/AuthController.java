package com.travel.agent.controller;

import com.travel.agent.dto.ApiResponse;
import com.travel.agent.dto.AuthDtos;
import com.travel.agent.dto.ExportDtos;
import com.travel.agent.entity.User;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.security.AuthCookieService;
import com.travel.agent.service.AccountDeletionService;
import com.travel.agent.service.AccountExportService;
import com.travel.agent.service.AuthService;
import com.travel.agent.service.ProfileService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final ProfileService profileService;
    private final AuthCookieService authCookieService;
    private final AccountDeletionService accountDeletionService;
    private final AccountExportService accountExportService;
    private final PasswordEncoder passwordEncoder;

    @PostMapping("/register")
    public ApiResponse<AuthDtos.AuthResponse> register(@Valid @RequestBody AuthDtos.RegisterRequest request,
                                                       HttpServletResponse response) {
        AuthDtos.AuthResponse auth = authService.register(request.getUsername(), request.getPassword(), request.getNickname());
        authCookieService.write(response, auth.getToken());
        return ApiResponse.ok(auth);
    }

    @PostMapping("/login")
    public ApiResponse<AuthDtos.AuthResponse> login(@Valid @RequestBody AuthDtos.LoginRequest request,
                                                    HttpServletResponse response) {
        AuthDtos.AuthResponse auth = authService.login(request.getUsername(), request.getPassword());
        authCookieService.write(response, auth.getToken());
        return ApiResponse.ok(auth);
    }

    /**
     * 恢复登录态：页面刷新后内存里的用户信息没了，凭 httpOnly Cookie 换回用户资料。
     * 未登录由安全链统一返回 401，前端据此跳登录页。
     */
    @GetMapping("/me")
    public ApiResponse<AuthDtos.AuthResponse> me(Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(AuthDtos.AuthResponse.of(null, user));
    }

    /**
     * 更新个人资料（V41）：昵称 / 简介，null = 保持原值、空白串 = 清空。
     * 返回公开资料（不含 token）；前端只回填 user，不动登录 token。
     */
    @PutMapping("/me")
    public ApiResponse<AuthDtos.ProfileResponse> updateMe(
            @Valid @RequestBody AuthDtos.ProfileUpdateRequest request, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(AuthDtos.ProfileResponse.from(
                profileService.updateProfile(user.getId(), request)));
    }

    /** 上传头像（V41）：multipart file；类型由文件头校验，单张 ≤2MB，不计照片配额 */
    @PostMapping("/me/avatar")
    public ApiResponse<AuthDtos.ProfileResponse> uploadAvatar(
            @RequestParam("file") MultipartFile file, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(AuthDtos.ProfileResponse.from(
                profileService.uploadAvatar(user.getId(), file)));
    }

    /** 删除头像（V41）：清 avatar_key 并在事务提交后删对象；幂等 */
    @DeleteMapping("/me/avatar")
    public ApiResponse<AuthDtos.ProfileResponse> deleteAvatar(Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(AuthDtos.ProfileResponse.from(
                profileService.deleteAvatar(user.getId())));
    }

    /**
     * 账号级数据导出（数据可携带）：本人全部可见数据的 JSON 快照。
     *
     * <p>身份只从已认证的 {@link Authentication} 解析，不接受用户 id 之类的入参，
     * 因此不存在「传别人 id 导出别人数据」的越权路径。
     *
     * <p>照片只给清单与访问地址（原图仍需本人凭证访问），不含二进制；内部执行追踪
     * （agent_run / agent_task / tool_call_trace）不在导出范围，理由见 {@link ExportDtos.AccountExport}。
     * 这是一个较重的读操作，由限流器的 export 桶单独计数（默认 5 分钟 3 次）。
     */
    @GetMapping("/me/export")
    public ApiResponse<ExportDtos.AccountExport> exportMe(Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(accountExportService.export(user.getId()));
    }

    /**
     * 注销账号：删除本人全部旅行、照片、会话与派生数据，并清掉登录 Cookie。
     *
     * <p>必须二次确认密码：只有 httpOnly Cookie 不足以证明「此刻是账号本人在操作」。
     * 请求体缺省或密码空白 → 400；密码错误 → 401「密码错误」（不区分账号是否存在，避免枚举）。
     * 用户已不存在（例如重复调用）→ 401，不落成 500。
     *
     * <p>照片文件由 {@link AccountDeletionService} 在数据库事务提交后清理；
     * 本方法只在删除成功后清 Cookie，失败路径保持登录态不变，便于用户重试。
     */
    @DeleteMapping("/me")
    public ApiResponse<Void> deleteMe(@RequestBody(required = false) AuthDtos.DeleteAccountRequest request,
                                      Authentication authentication,
                                      HttpServletResponse response) {
        if (request == null || request.getPassword() == null || request.getPassword().isBlank()) {
            throw new BusinessException(400, "请输入密码确认注销");
        }
        User user = authService.requireUser(authentication.getName());
        if (!passwordEncoder.matches(request.getPassword(), user.getPassword())) {
            throw new BusinessException(401, "密码错误");
        }
        accountDeletionService.deleteAccount(user.getId(), user.getUsername());
        authCookieService.clear(response);
        return ApiResponse.ok(null);
    }

    /** 登出：清掉浏览器里的登录 Cookie（幂等） */
    @PostMapping("/logout")
    public ApiResponse<Void> logout(HttpServletResponse response) {
        authCookieService.clear(response);
        return ApiResponse.ok(null);
    }
}
