package com.travel.agent.controller;

import com.travel.agent.dto.ApiResponse;
import com.travel.agent.dto.ExpenseDtos;
import com.travel.agent.entity.Expense;
import com.travel.agent.entity.Trip;
import com.travel.agent.entity.User;
import com.travel.agent.service.AuthService;
import com.travel.agent.service.ExpenseService;
import com.travel.agent.service.TripService;
import com.travel.agent.util.Dates;
import com.travel.agent.util.Paging;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequiredArgsConstructor
public class ExpenseController {

    private final ExpenseService expenseService;
    private final TripService tripService;
    private final AuthService authService;

    @GetMapping("/api/trips/{tripId}/expenses")
    public ApiResponse<List<ExpenseDtos.ExpenseDTO>> list(
            @PathVariable Long tripId,
            @RequestParam(defaultValue = "" + Paging.DEFAULT_PAGE_LIMIT) int limit,
            @RequestParam(defaultValue = "0") int offset,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        tripService.getOwned(tripId, user.getId());
        int size = Paging.normalizeLimit(limit);
        int from = Paging.normalizeOffset(offset);
        var page = expenseService.page(tripId, from, size);
        return ApiResponse.ok(page.getContent(), Paging.meta(page.getTotalElements(), size, from));
    }

    @PostMapping("/api/trips/{tripId}/expenses")
    public ApiResponse<ExpenseDtos.ExpenseDTO> add(@PathVariable Long tripId,
                                                   @Valid @RequestBody ExpenseDtos.AddExpenseRequest request,
                                                   Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        tripService.getOwned(tripId, user.getId());
        LocalDate spentAt = request.getSpentAt() == null || request.getSpentAt().isBlank()
                ? LocalDate.now() : Dates.parseDate(request.getSpentAt(), "消费日期");
        Expense saved = expenseService.add(tripId, user.getId(), request.getCategory(),
                request.getAmount(), request.getNote(), spentAt, request.getPaymentMethod());
        return ApiResponse.ok(ExpenseDtos.ExpenseDTO.from(saved));
    }

    /** 修改账单：归属校验按 user_id，未关联行程的通用账目同样适用 */
    @PutMapping("/api/expenses/{id}")
    public ApiResponse<ExpenseDtos.ExpenseDTO> update(
            @PathVariable Long id,
            @Valid @RequestBody ExpenseDtos.UpdateExpenseRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        LocalDate spentAt = request.getSpentAt() == null || request.getSpentAt().isBlank()
                ? null : Dates.parseDate(request.getSpentAt(), "消费日期");
        Expense saved = expenseService.updateOwned(id, user.getId(), request.getCategory(),
                request.getAmount(), request.getNote(), spentAt, request.getPaymentMethod());
        return ApiResponse.ok(ExpenseDtos.ExpenseDTO.from(saved));
    }

    /** 通用记账（未关联行程）：日常消费不要求先建行程；响应与行程账单同构 */
    @PostMapping("/api/expenses")
    public ApiResponse<ExpenseDtos.ExpenseDTO> addGeneral(
            @Valid @RequestBody ExpenseDtos.AddExpenseRequest request,
            Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        LocalDate spentAt = request.getSpentAt() == null || request.getSpentAt().isBlank()
                ? LocalDate.now() : Dates.parseDate(request.getSpentAt(), "消费日期");
        Expense saved = expenseService.add(null, user.getId(), request.getCategory(),
                request.getAmount(), request.getNote(), spentAt, request.getPaymentMethod());
        return ApiResponse.ok(ExpenseDtos.ExpenseDTO.from(saved));
    }

    /** 首页记账总览：跨行程统计 + 最近记录 */
    @GetMapping("/api/expenses/overview")
    public ApiResponse<ExpenseDtos.ExpenseOverview> overview(Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        return ApiResponse.ok(expenseService.overview(user.getId()));
    }

    @DeleteMapping("/api/expenses/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id, Authentication authentication) {
        User user = authService.requireUser(authentication.getName());
        Expense expense = expenseService.findById(id);
        if (expense.getTripId() == null) {
            // 未关联行程的通用账目没有行程可校验，按 user_id 校验归属
            expenseService.deleteOwned(id, user.getId());
        } else {
            Trip trip = tripService.getOwned(expense.getTripId(), user.getId());
            expenseService.delete(trip.getId(), id);
        }
        return ApiResponse.ok(null);
    }
}
