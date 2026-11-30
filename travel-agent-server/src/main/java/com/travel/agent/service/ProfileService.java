package com.travel.agent.service;

import com.travel.agent.dto.AuthDtos;
import com.travel.agent.entity.User;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * 个人资料（V41）：昵称 / 简介 / 头像。
 *
 * <p>头像复用现有 {@link PhotoStore}（本地或 S3 同一条链路），只存对象 key；**不计照片配额**
 * （PhotoQuotaService 只统计三张旅行照片表，头像是账号资料）。单张上限 2MB，比照片通道更严。
 * 换头像 / 删头像都在事务提交后删除旧对象（先删行后删文件，最坏留孤儿文件，不会裂图）。
 *
 * <p>头像读取按 id：任意已登录（或带 media-read 票据）的用户都能读到别人的头像——头像属于
 * 公开资料；用户不存在或没设置头像一律 404。
 */
@Service
@RequiredArgsConstructor
public class ProfileService {

    /** 头像单张上限：头像是小图，限制比照片通道（10MB）更严 */
    public static final long MAX_AVATAR_BYTES = 2L * 1024 * 1024;

    /** 头像对象名前缀：与旅行照片共用存储时便于识别与清理，不占用迁移列 */
    private static final String AVATAR_PREFIX = "avatar_";

    private final UserRepository userRepository;
    private final PhotoStore storage;

    /** 昵称 / 简介：null = 保持原值，空白串 = 清空（不写空字符串） */
    @Transactional
    public User updateProfile(Long userId, AuthDtos.ProfileUpdateRequest request) {
        User user = require(userId);
        if (request.getNickname() != null) {
            user.setNickname(trimToNull(request.getNickname()));
        }
        if (request.getBio() != null) {
            user.setBio(trimToNull(request.getBio()));
        }
        return userRepository.save(user);
    }

    /** 上传头像：类型由文件头校验（复用 PhotoUploadPolicy），换下旧对象在提交后删除 */
    @Transactional
    public User uploadAvatar(Long userId, MultipartFile file) {
        User user = require(userId);
        if (file == null || file.isEmpty()) {
            throw new BusinessException(400, "请选择头像图片");
        }
        if (file.getSize() > MAX_AVATAR_BYTES) {
            throw new BusinessException(400, "头像不能超过 2MB");
        }
        PhotoUploadPolicy.Prepared prepared = PhotoUploadPolicy.prepare(file);
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BusinessException(400, "无法读取上传文件，请重试");
        }
        String storedName = AVATAR_PREFIX + prepared.storedName();
        storage.store(bytes, storedName, prepared.contentType());
        String previous = user.getAvatarKey();
        user.setAvatarKey(storedName);
        User saved = userRepository.save(user);
        if (previous != null && !previous.equals(storedName)) {
            PhotoFileDeletion.afterCommit(storage, List.of(previous));
        }
        return saved;
    }

    /** 删除头像：清列 + 提交后删文件；没设置时是幂等 no-op */
    @Transactional
    public User deleteAvatar(Long userId) {
        User user = require(userId);
        String previous = user.getAvatarKey();
        if (previous == null) {
            return user;
        }
        user.setAvatarKey(null);
        User saved = userRepository.save(user);
        PhotoFileDeletion.afterCommit(storage, List.of(previous));
        return saved;
    }

    public StoredAvatar avatar(Long userId) {
        User user = require(userId);
        String key = user.getAvatarKey();
        if (key == null) {
            throw new BusinessException(404, "该用户还没有设置头像");
        }
        if (!storage.exists(key)) {
            throw new BusinessException(404, "头像文件不存在（可能已被清理）");
        }
        return new StoredAvatar(contentTypeOf(key), storage.read(key));
    }

    /** 头像资源：contentType 由对象名扩展名还原（上传时类型已由文件头校验过） */
    public record StoredAvatar(String contentType, Resource resource) {
    }

    private User require(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(404, "用户不存在或无权访问"));
    }

    private static String contentTypeOf(String storedName) {
        String name = storedName.toLowerCase(Locale.ROOT);
        if (name.endsWith(".png")) {
            return "image/png";
        }
        if (name.endsWith(".webp")) {
            return "image/webp";
        }
        if (name.endsWith(".gif")) {
            return "image/gif";
        }
        if (name.endsWith(".bmp")) {
            return "image/bmp";
        }
        if (name.endsWith(".heic") || name.endsWith(".heif")) {
            return "image/heic";
        }
        return "image/jpeg";
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}