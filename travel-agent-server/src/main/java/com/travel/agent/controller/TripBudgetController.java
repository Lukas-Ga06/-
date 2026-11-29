package com.travel.agent.controller;

import com.travel.agent.dto.ApiResponse;
import com.travel.agent.dto.BudgetDtos;
import com.travel.agent.entity.User;
import com.travel.agent.service.AuthService;
import com.travel.agent.service.BudgetExecutionService;
import com.travel.agent.service.TripBudgetService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 行程预算：总额编辑与分类预算设置（P0-3）。 */
@RestController
@RequiredArgsConstructor
public class TripBudgetController {

    private final TripBudgetService tripBudgetService;
    private final BudgetExecutionService budgetExecutionService;
    private final AuthService authService;

    @GetMapping("/api/trips/{id}/budget/categories")
    public ApiResponse<List<BudgetDtos.CategoryBudgetSetting>> categories(
            @PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(tripBudgetService.listSettings(id, user.getId()));
    }

    /** 全量覆盖：未出现的分类会被清空；返回覆盖后的 6 个分类 */
    @PutMapping("/api/trips/{id}/budget/categories")
    public ApiResponse<List<BudgetDtos.CategoryBudgetSetting>> replaceCategories(
            @PathVariable Long id,
            @Valid @RequestBody BudgetDtos.CategoryBudgetSettingsRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(tripBudgetService.replaceSettings(id, user.getId(), request));
    }

    /** 总预算：null 表示清空；返回刷新后的预算执行摘要 */
    @PutMapping("/api/trips/{id}/budget")
    public ApiResponse<BudgetDtos.BudgetExecution> updateTotal(
            @PathVariable Long id,
            @Valid @RequestBody BudgetDtos.BudgetTotalRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        tripBudgetService.updateTotal(id, user.getId(), request.getBudget());
        return ApiResponse.ok(budgetExecutionService.forTrip(id, user.getId()));
    }
}
