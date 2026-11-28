package com.travel.agent.controller;

import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 目的地补全接口 {@code GET /api/cities/search} 的 HTTP 契约。
 *
 * <p>test profile 里 {@code travel.amap.key} 为空，因此这里只覆盖内置目录路径：
 * 在线补全的外呼由 {@code CitySearchServiceTest} 用替身覆盖，本类不触网。
 */
class CitySearchApiTest extends IntegrationTestSupport {

    @Test
    @DisplayName("内置城市命中：返回城市名，source=builtin，坐标允许为 null")
    void builtinHitReturnsSuggestion() throws Exception {
        Account account = registerNew();

        mockMvc.perform(get("/api/cities/search")
                        .param("q", "杭州")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data[0].name").value("杭州"))
                .andExpect(jsonPath("$.data[0].source").value("builtin"))
                // 内置候选不带坐标：高德未配置时没有在线候选，lat/lng 必须是 null 而不是 0
                .andExpect(jsonPath("$.data[0].lat").value(nullValue()))
                .andExpect(jsonPath("$.data[0].lng").value(nullValue()));
    }

    @Test
    @DisplayName("包含命中：输入城市名的一部分也能补全（家庄 → 石家庄、岛湖 → 千岛湖）")
    void containsMatchAlsoWorks() throws Exception {
        Account account = registerNew();

        mockMvc.perform(get("/api/cities/search")
                        .param("q", "家庄")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].name").value("石家庄"));

        mockMvc.perform(get("/api/cities/search")
                        .param("q", "岛湖")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].name").value("千岛湖"));
    }

    @Test
    @DisplayName("归一化：带「市」后缀的输入按同一城市补全，返回名不带后缀")
    void suffixIsNormalized() throws Exception {
        Account account = registerNew();

        mockMvc.perform(get("/api/cities/search")
                        .param("q", "杭州市")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].name").value("杭州"))
                .andExpect(jsonPath("$.data[0].source").value("builtin"));
    }

    @Test
    @DisplayName("查询过短（含缺参、空白）：200 + 空数组，不报 400")
    void shortQueryReturnsEmptyList() throws Exception {
        Account account = registerNew();

        mockMvc.perform(get("/api/cities/search")
                        .param("q", "杭")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));

        mockMvc.perform(get("/api/cities/search")
                        .param("q", "  ")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));

        mockMvc.perform(get("/api/cities/search")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
    }

    @Test
    @DisplayName("limit 边界收敛到 1..20：0 按 1 条处理，超大值不报错也不超过上限")
    void limitIsClamped() throws Exception {
        Account account = registerNew();

        mockMvc.perform(get("/api/cities/search")
                        .param("q", "岛湖")
                        .param("limit", "0")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].name").value("千岛湖"));

        mockMvc.perform(get("/api/cities/search")
                        .param("q", "岛湖")
                        .param("limit", "999")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(lessThanOrEqualTo(20))))
                .andExpect(jsonPath("$.data[*].source", everyItem(org.hamcrest.Matchers.is("builtin"))));
    }

    @Test
    @DisplayName("未登录：401 + 统一错误体，不返回候选")
    void unauthenticatedIsRejected() throws Exception {
        mockMvc.perform(get("/api/cities/search").param("q", "杭州"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }
}