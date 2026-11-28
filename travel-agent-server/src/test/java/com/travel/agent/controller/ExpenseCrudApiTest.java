package com.travel.agent.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 通用记账（P0-3）：POST /api/expenses、PUT /api/expenses/{id} 与归属校验。
 *
 * <p>通用账目的 trip_id 为空，没有行程可用来校验归属，只能按 user_id；
 * 跨用户修改/删除统一 404，不能暴露记录是否存在。
 */
class ExpenseCrudApiTest extends IntegrationTestSupport {

    @Test
    void createUpdateAndDeleteGeneralExpense() throws Exception {
        Account account = registerNew();

        JsonNode created = body(mockMvc.perform(post("/api/expenses")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"餐饮\",\"amount\":45.50,\"note\":\"午餐\","
                                + "\"spentAt\":\"2026-11-28\",\"paymentMethod\":\"微信支付\"}"))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        long expenseId = created.path("id").asLong();
        assertThat(expenseId).isPositive();
        assertThat(created.path("tripId").isNull()).isTrue();
        assertThat(created.path("amount").decimalValue()).isEqualByComparingTo("45.50");

        JsonNode overview = body(mockMvc.perform(get("/api/expenses/overview")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        assertThat(overview.path("totalSpent").decimalValue()).isEqualByComparingTo("45.50");

        JsonNode updated = body(mockMvc.perform(put("/api/expenses/" + expenseId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":60.00,\"note\":\"晚餐\",\"category\":\"餐饮\"}"))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        assertThat(updated.path("amount").decimalValue()).isEqualByComparingTo("60.00");
        assertThat(updated.path("note").asText()).isEqualTo("晚餐");

        mockMvc.perform(delete("/api/expenses/" + expenseId)
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk());
    }

    @Test
    void crossUserMutationReturns404AndInvalidAmountReturns400() throws Exception {
        Account owner = registerNew();
        Account other = registerNew();

        JsonNode created = body(mockMvc.perform(post("/api/expenses")
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"交通\",\"amount\":12.00}"))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        long expenseId = created.path("id").asLong();

        mockMvc.perform(put("/api/expenses/" + expenseId)
                        .header("Authorization", other.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":1.00}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/expenses/" + expenseId)
                        .header("Authorization", other.bearer()))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/expenses")
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"餐饮\",\"amount\":0}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/expenses")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"餐饮\",\"amount\":18.00}"))
                .andExpect(status().isUnauthorized());
    }
}