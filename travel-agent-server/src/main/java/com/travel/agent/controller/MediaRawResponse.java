package com.travel.agent.controller;

import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * 原图响应（行程照片 / 足迹照片 / 日记照片共用）。
 *
 * <p>安全头逐条有原因：类型已由文件头推导（不会出现 svg），再用 nosniff + CSP 兜住
 * 「直接把原图链接当页面打开」的场景，避免任何脚本在该源上执行；票据可能出现在 URL 里，
 * 因此不缓存（避免带凭证的响应留在共享缓存/磁盘）且不发 Referer，防止 URL 经第三方链接二次泄漏。
 * 这里覆盖了早期「private, max-age=86400」的缓存策略，缓存换安全是有意取舍。
 */
final class MediaRawResponse {

    private MediaRawResponse() {
    }

    static ResponseEntity<Resource> of(String contentType, Resource resource) {
        MediaType type = contentType == null
                ? MediaType.APPLICATION_OCTET_STREAM
                : MediaType.parseMediaType(contentType);
        return ResponseEntity.ok()
                .contentType(type)
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .header("Content-Disposition", "inline")
                .header("Cache-Control", "private, no-store")
                .header("Referrer-Policy", "no-referrer")
                .body(resource);
    }
}