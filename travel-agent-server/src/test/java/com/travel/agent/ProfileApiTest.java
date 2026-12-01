package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 个人资料 API（V41）：昵称 / 简介更新、头像上传 / 读取 / 替换 / 删除、票据兜底与归属边界。
 *
 * <p>产品口径：
 * <ul>
 *   <li>PUT 语义与足迹一致：null = 保持原值，空白串 = 清空；用户名与登录标识不在这里改；</li>
 *   <li>头像只存 PhotoStore 对象 key，不计照片配额；换头像 / 删头像提交后删旧对象；</li>
 *   <li>头像是公开资料：任意已登录用户都能读；用户不存在 / 没设置头像 404；</li>
 *   <li>&lt;img&gt; 不能带 Authorization，读取地址支持 media-read 票据。</li>
 * </ul>
 */
class ProfileApiTest extends IntegrationTestSupport {

    private static byte[] pngOf(int width, int height, Color color) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(color);
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static MockMultipartFile avatarFile(byte[] bytes, String name) {
        return new MockMultipartFile("file", name, "image/png", bytes);
    }

    private String mediaTicket(Account account) throws Exception {
        return body(mockMvc.perform(post("/api/access-ticket?purpose=media-read")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn()).path("data").path("ticket").asText();
    }

    @Test
    @DisplayName("资料更新：GET /auth/me 带 bio/avatarUrl；PUT 只覆盖传入字段，空白串清空")
    void profileUpdateSemantics() throws Exception {
        Account account = registerNew();

        mockMvc.perform(get("/api/auth/me").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(account.id()))
                .andExpect(jsonPath("$.data.bio").value(nullValue()))
                .andExpect(jsonPath("$.data.avatarUrl").value(nullValue()));

        JsonNode updated = body(mockMvc.perform(put("/api/auth/me")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"新昵称\",\"bio\":\"爱旅行，也爱记录。\"}"))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        assertThat(updated.path("nickname").asText()).isEqualTo("新昵称");
        assertThat(updated.path("bio").asText()).isEqualTo("爱旅行，也爱记录。");

        // 只传 bio：nickname 保持；空白串清空 bio
        JsonNode cleared = body(mockMvc.perform(put("/api/auth/me")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bio\":\"   \"}"))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        assertThat(cleared.path("nickname").asText()).isEqualTo("新昵称");
        assertThat(cleared.path("bio").isNull()).isTrue();

        // 超长简介 400；未登录 401
        String tooLong = "a".repeat(501);
        mockMvc.perform(put("/api/auth/me")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bio\":\"" + tooLong + "\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/auth/me")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"x\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("头像：上传 → 本人/他人/票据读取 → 替换 → 删除；非法文件与未知用户 404/400")
    void avatarLifecycle() throws Exception {
        Account owner = registerNew();
        Account other = registerNew();
        byte[] first = pngOf(32, 32, Color.ORANGE);

        JsonNode uploaded = body(mockMvc.perform(multipart("/api/auth/me/avatar")
                        .file(avatarFile(first, "头像.png"))
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        String avatarUrl = uploaded.path("avatarUrl").asText();
        assertThat(avatarUrl).isEqualTo("/api/users/" + owner.id() + "/avatar/raw");

        // 本人与别的登录用户都能读（头像是公开资料）
        MvcResult raw = mockMvc.perform(get(avatarUrl).header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andReturn();
        assertThat(raw.getResponse().getContentAsByteArray()).isEqualTo(first);
        mockMvc.perform(get(avatarUrl).header("Authorization", other.bearer()))
                .andExpect(status().isOk());

        // <img> 兜底：票据不带 Authorization 也能读；无凭证 401
        String ticket = mediaTicket(owner);
        mockMvc.perform(get(avatarUrl + "?ticket=" + ticket))
                .andExpect(status().isOk());
        mockMvc.perform(get(avatarUrl)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/users/999999/avatar/raw")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isNotFound());

        // 换头像：对象内容随新图变化（旧对象在提交后清理）
        byte[] second = pngOf(32, 32, Color.BLUE);
        mockMvc.perform(multipart("/api/auth/me/avatar")
                        .file(avatarFile(second, "新头像.png"))
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk());
        MvcResult replaced = mockMvc.perform(get(avatarUrl).header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(replaced.getResponse().getContentAsByteArray()).isEqualTo(second);

        // 非法文件 400（不是图片）
        mockMvc.perform(multipart("/api/auth/me/avatar")
                        .file(new MockMultipartFile("file", "a.txt", MediaType.TEXT_PLAIN_VALUE,
                                "not an image".getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isBadRequest());

        // 删除头像：avatarUrl 变 null，读取 404；重复删除幂等
        JsonNode removed = body(mockMvc.perform(delete("/api/auth/me/avatar")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        assertThat(removed.path("avatarUrl").isNull()).isTrue();
        mockMvc.perform(get(avatarUrl).header("Authorization", owner.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/auth/me/avatar").header("Authorization", owner.bearer()))
                .andExpect(status().isOk());
    }
}