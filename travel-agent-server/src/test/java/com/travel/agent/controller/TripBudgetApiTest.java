package com.travel.agent.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 行程预算（P0-3）：总预算编辑、分类预算全量覆盖、归属校验，以及账单修改接口。
 *
 * <p>金额断言统一用 {@link BigDecimal}，不经过 double；跨用户一律 404，未登录 401。
 */
class TripBudgetApiTest extends IntegrationTestSupport {

    private long createTrip(Account owner) throws Exception {
        LocalDate start = LocalDate.now().plusDays(30);
        LocalDate end = start.plusDays(3);
        MvcResult result = mockMvc.perform(post("/api/trips")
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(("{\"name\":\"预算测试\",\"destination\":\"上海\","
                                + "\"startDate\":\"%s\",\"endDate\":\"%s\",\"budget\":3000}")
                                .formatted(start, end)))
                .andExpect(status().isOk())
                .andReturn();
        return body(result).path("data").path("id").asLong();
    }

    private static BigDecimal categoryAmount(JsonNode rows, String category) {
        for (JsonNode row : rows) {
            if (category.equals(row.path("category").asText())) {
                return row.path("amount").decimalValue();
            }
        }
        throw new AssertionError("分类不存在: " + category);
    }

    private static BigDecimal executionCategoryBudget(JsonNode rows, String category) {
        for (JsonNode row : rows) {
            if (category.equals(row.path("category").asText())) {
                return row.path("budget").decimalValue();
            }
        }
        throw new AssertionError("预算执行里没有分类: " + category);
    }

    @Test
    @DisplayName("总预算与分类预算都可保存；分类预算未设置项按 0 返回，预算执行带出预算值")
    void totalAndCategoryBudgetsArePersisted() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account);

        mockMvc.perform(put("/api/trips/" + tripId + "/budget")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"budget\":2800}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.budget").value(2800));

        mockMvc.perform(put("/api/trips/" + tripId + "/budget/categories")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categories\":[{\"category\":\"住宿\",\"amount\":1200},"
                                + "{\"category\":\"餐饮\",\"amount\":600}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(6)));

        MvcResult settings = mockMvc.perform(get("/api/trips/" + tripId + "/budget/categories")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(6)))
                .andReturn();
        JsonNode rows = body(settings).path("data");
        assertThat(categoryAmount(rows, "住宿")).isEqualByComparingTo("1200");
        assertThat(categoryAmount(rows, "餐饮")).isEqualByComparingTo("600");
        assertThat(categoryAmount(rows, "交通")).isEqualByComparingTo("0");

        MvcResult execution = mockMvc.perform(get("/api/trips/" + tripId + "/budget")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode data = body(execution).path("data");
        assertThat(data.path("budget").decimalValue()).isEqualByComparingTo("2800");
        assertThat(executionCategoryBudget(data.path("categories"), "住宿"))
                .isEqualByComparingTo("1200");

        // 全量覆盖：住宿归零后，GET 与预算执行都应按 0 处理
        mockMvc.perform(put("/api/trips/" + tripId + "/budget/categories")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categories\":[{\"category\":\"住宿\",\"amount\":0}]}"))
                .andExpect(status().isOk());
        MvcResult after = mockMvc.perform(get("/api/trips/" + tripId + "/budget/categories")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(categoryAmount(body(after).path("data"), "住宿")).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("非法分类 / 负数 / 重复分类都 400")
    void invalidCategoryBudgetsAreRejected() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account);

        mockMvc.perform(put("/api/trips/" + tripId + "/budget/categories")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categories\":[{\"category\":\"不存在\",\"amount\":100}]}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/trips/" + tripId + "/budget/categories")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categories\":[{\"category\":\"餐饮\",\"amount\":-1}]}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/trips/" + tripId + "/budget/categories")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categories\":[{\"category\":\"餐饮\",\"amount\":100},"
                                + "{\"category\":\"餐饮\",\"amount\":200}]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("跨用户读写预算 404，未登录 401")
    void budgetIsOwnerScoped() throws Exception {
        Account owner = registerNew();
        Account intruder = registerNew();
        long tripId = createTrip(owner);

        mockMvc.perform(put("/api/trips/" + tripId + "/budget")
                        .header("Authorization", intruder.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"budget\":1}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/trips/" + tripId + "/budget/categories")
                        .header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/trips/" + tripId + "/budget/categories"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("账单修改只覆盖传入字段；金额 0 拒绝；跨用户 404")
    void expenseUpdateIsPartialAndOwnerScoped() throws Exception {
        Account owner = registerNew();
        Account intruder = registerNew();
        long tripId = createTrip(owner);

        MvcResult created = mockMvc.perform(post("/api/trips/" + tripId + "/expenses")
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"餐饮\",\"amount\":100,\"note\":\"午餐\",\"paymentMethod\":\"现金\"}"))
                .andExpect(status().isOk())
                .andReturn();
        long expenseId = body(created).path("data").path("id").asLong();

        mockMvc.perform(put("/api/expenses/" + expenseId)
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":120.5,\"category\":\"交通\",\"note\":\"打车\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.amount").value(120.5))
                .andExpect(jsonPath("$.data.category").value("交通"))
                .andExpect(jsonPath("$.data.note").value("打车"))
                // 未传的支付方式保持原值
                .andExpect(jsonPath("$.data.paymentMethod").value("现金"));

        mockMvc.perform(put("/api/expenses/" + expenseId)
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":0}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/expenses/" + expenseId)
                        .header("Authorization", intruder.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":10}"))
                .andExpect(status().isNotFound());
    }
}
