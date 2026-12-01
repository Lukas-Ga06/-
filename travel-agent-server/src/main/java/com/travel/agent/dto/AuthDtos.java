package com.travel.agent.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

public class AuthDtos {

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LoginRequest {
        @NotBlank(message = "不能为空")
        private String username;
        @NotBlank(message = "不能为空")
        private String password;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RegisterRequest {
        @NotBlank(message = "不能为空")
        @Size(min = 3, max = 32, message = "长度需为 3-32 个字符")
        private String username;
        @NotBlank(message = "不能为空")
        @Size(min = 6, max = 64, message = "长度需为 6-64 个字符")
        private String password;
        @Size(max = 32, message = "长度不能超过 32 个字符")
        private String nickname;
    }

    /**
     * 注销账号的确认凭据。
     *
     * <p>请求体整体可选，但一旦提供，{@code password} 必须非空白——只凭 httpOnly Cookie
     * 不能删除账号（浏览器被借用、CSRF 之外的误触都要再确认一次）。密码错误与账号不存在
     * 统一按 401 处理，不向调用方泄露账号是否存在。
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DeleteAccountRequest {
        private String password;
    }

    /**
     * 资料更新（V41）：nickname / bio 都可空，null = 保持原值，空白串 = 清空。
     * 用户名不在这里改：登录标识的变更涉及 token 版本，走独立入口。
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProfileUpdateRequest {
        @Size(max = 100, message = "昵称不能超过 100 个字符")
        private String nickname;
        @Size(max = 500, message = "简介不能超过 500 个字符")
        private String bio;
    }

    /** 资料响应（V41）：只含公开资料，不含 token / password / tokenVersion */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProfileResponse {
        private Long id;
        private String username;
        private String nickname;
        private String bio;
        /** 未设置头像时为 null；读取需带 media-read 票据或登录态 */
        private String avatarUrl;

        public static ProfileResponse from(com.travel.agent.entity.User user) {
            return ProfileResponse.builder()
                    .id(user.getId())
                    .username(user.getUsername())
                    .nickname(user.getNickname())
                    .bio(user.getBio())
                    .avatarUrl(avatarUrlOf(user))
                    .build();
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AuthResponse {
        private String token;
        private Long id;
        private String username;
        private String nickname;
        /** V41：简介与头像地址；未设置时为 null */
        private String bio;
        private String avatarUrl;

        public static AuthResponse of(String token, com.travel.agent.entity.User user) {
            return AuthResponse.builder()
                    .token(token)
                    .id(user.getId())
                    .username(user.getUsername())
                    .nickname(user.getNickname())
                    .bio(user.getBio())
                    .avatarUrl(avatarUrlOf(user))
                    .build();
        }
    }

    /** 头像地址（V41）：只存对象 key，对外只在有头像时给读取地址 */
    private static String avatarUrlOf(com.travel.agent.entity.User user) {
        return user.getAvatarKey() == null
                ? null
                : "/api/users/" + user.getId() + "/avatar/raw";
    }
}
