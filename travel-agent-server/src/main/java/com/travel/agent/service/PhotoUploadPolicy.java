package com.travel.agent.service;

import com.travel.agent.exception.BusinessException;
import com.travel.agent.util.ImageSignatures;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 照片上传的统一校验与落盘命名（行程照片 / 足迹照片 / 日记照片共用）。
 *
 * <p>为什么抽出来：三个通道的图片白名单、大小上限与「类型由文件头推导」这三条规则必须完全一致，
 * 各写一份迟早会漂移（例如某处忘了拒绝 SVG，或单张上限写成 5MB）。这里只做「能不能存」，
 * 不涉及归属、配额与落盘——那些由各 Service 负责。
 *
 * <p>安全口径：只认 {@link #ALLOWED_MIME} 里的栅格格式，不接受 {@code image/} 前缀匹配
 * （{@code image/svg+xml} 可内嵌脚本，存下来就是存储型 XSS）；最终类型以文件头为准，
 * 客户端声明的 MIME 与文件名只用于「放宽拒绝」而不用于决定响应类型。
 */
public final class PhotoUploadPolicy {

    /** 单张照片上限 10MB：三张照片表共用同一口径 */
    public static final long MAX_BYTES = 10L * 1024 * 1024;

    /** 允许的图片扩展名（有些客户端/系统不带 MIME 头，只能靠扩展名判断） */
    private static final Set<String> IMAGE_EXT = Set.of(
            ".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp", ".heic", ".heif");

    private static final Set<String> ALLOWED_MIME = Set.of(
            "image/jpeg", "image/png", "image/webp", "image/gif", "image/bmp", "image/heic", "image/heif");

    private PhotoUploadPolicy() {
    }

    /** 校验通过后的落盘参数：类型与存储名都由服务端推导，不回显客户端声明 */
    public record Prepared(String contentType, String storedName) {
    }

    /**
     * 校验一张待上传的照片并生成服务端的存储名（UUID + 由文件头推导的扩展名）。
     * 不通过时抛 400（空文件 / 超过 10MB / 非白名单图片 / 内容不是可识别的图片）。
     */
    public static Prepared prepare(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(400, "请选择要上传的照片");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new BusinessException(400, "单张照片不能超过 10MB");
        }
        String declaredType = normalizeMime(file.getContentType());
        String ext = rawExtension(file.getOriginalFilename());
        boolean allowedByType = ALLOWED_MIME.contains(declaredType);
        boolean allowedByExt = ext != null && IMAGE_EXT.contains(ext);
        if (!allowedByType && !allowedByExt) {
            throw new BusinessException(400, "只支持 jpg/png/webp/gif/bmp/heic 图片，不支持 svg 等矢量格式");
        }

        // 以文件头为准：声明成图片但内容不是图片（或声明成 svg）一律拒绝
        String detectedType = detectType(file);
        if (detectedType == null) {
            throw new BusinessException(400, "文件内容不是可识别的图片，请重新选择");
        }
        String storedName = UUID.randomUUID().toString().replace("-", "")
                + ImageSignatures.extensionOf(detectedType);
        return new Prepared(detectedType, storedName);
    }

    private static String detectType(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            return ImageSignatures.detect(in);
        } catch (IOException e) {
            throw new BusinessException(400, "无法读取上传文件，请重试");
        }
    }

    /** 去掉 charset 等参数并归一化别名，避免 "image/jpg"、"IMAGE/PNG; charset=utf-8" 之类绕过白名单 */
    private static String normalizeMime(String raw) {
        if (raw == null) {
            return "";
        }
        String mime = raw.split(";")[0].trim().toLowerCase(Locale.ROOT);
        return "image/jpg".equals(mime) ? "image/jpeg" : mime;
    }

    /** 原始扩展名；无法识别时返回 null（用于校验） */
    private static String rawExtension(String originalName) {
        if (originalName == null) {
            return null;
        }
        int dot = originalName.lastIndexOf('.');
        if (dot < 0 || dot == originalName.length() - 1) {
            return null;
        }
        String ext = originalName.substring(dot).toLowerCase(Locale.ROOT);
        return ext.matches("\\.[a-z0-9]{1,5}") ? ext : null;
    }
}