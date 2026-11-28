package com.travel.agent.service;

import com.travel.agent.dto.BudgetDtos;
import com.travel.agent.entity.Expense;
import com.travel.agent.entity.Trip;
import com.travel.agent.entity.TripBudget;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.TripBudgetRepository;
import com.travel.agent.repository.TripRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 行程分类预算（V34）：与 trip.budget 总额并存。
 *
 * <p>分类口径固定为记账的 6 个常量；设置采用全量覆盖（未出现的分类清空），
 * 这样前端一次提交即可表达「把住宿改成 1200、餐饮清空」，不依赖逐项 diff。
 */
@Service
@RequiredArgsConstructor
public class TripBudgetService {

    private static final List<String> CATEGORY_ORDER = List.of(
            Expense.CAT_FOOD, Expense.CAT_TRANSPORT, Expense.CAT_HOTEL,
            Expense.CAT_TICKET, Expense.CAT_SHOPPING, Expense.CAT_OTHER);
    private static final Set<String> CATEGORIES = Set.copyOf(CATEGORY_ORDER);

    private final TripBudgetRepository budgetRepository;
    private final TripRepository tripRepository;
    private final TripService tripService;

    /** 返回全部 6 个分类（未设置的金额为 0），前端不用自己补齐缺失项 */
    public List<BudgetDtos.CategoryBudgetSetting> listSettings(Long tripId, Long userId) {
        tripService.getOwned(tripId, userId);
        Map<String, BigDecimal> amounts = categoryMap(tripId);
        return CATEGORY_ORDER.stream()
                .map(category -> BudgetDtos.CategoryBudgetSetting.builder()
                        .category(category)
                        .amount(amounts.getOrDefault(category, BigDecimal.ZERO))
                        .build())
                .toList();
    }

    @Transactional
    public List<BudgetDtos.CategoryBudgetSetting> replaceSettings(
            Long tripId, Long userId, BudgetDtos.CategoryBudgetSettingsRequest request) {
        tripService.getOwned(tripId, userId);
        Map<String, BigDecimal> amounts = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (BudgetDtos.CategoryBudgetSetting setting : request.getCategories()) {
            String category = setting.getCategory() == null ? "" : setting.getCategory().trim();
            if (!CATEGORIES.contains(category)) {
                throw new BusinessException(400, "不支持的预算分类: " + setting.getCategory());
            }
            if (!seen.add(category)) {
                throw new BusinessException(400, "预算分类重复: " + category);
            }
            BigDecimal amount = setting.getAmount();
            if (amount == null || amount.signum() < 0) {
                throw new BusinessException(400, "预算金额不能为负数");
            }
            amounts.put(category, amount);
        }
        budgetRepository.deleteByTripId(tripId);
        List<TripBudget> rows = amounts.entrySet().stream()
                .filter(entry -> entry.getValue().signum() != 0)
                .map(entry -> TripBudget.builder()
                        .tripId(tripId)
                        .category(entry.getKey())
                        .amount(entry.getValue())
                        .build())
                .toList();
        budgetRepository.saveAll(rows);
        return listSettings(tripId, userId);
    }

    /** 分类预算映射：BudgetService 拼装执行摘要时使用；没有设置的分类不出现 */
    public Map<String, BigDecimal> categoryMap(Long tripId) {
        Map<String, BigDecimal> map = new LinkedHashMap<>();
        for (TripBudget row : budgetRepository.findByTripIdOrderByIdAsc(tripId)) {
            map.put(row.getCategory(), row.getAmount());
        }
        return map;
    }

    /** 总预算仍存 trip.budget；只允许非负值，null 表示清空 */
    @Transactional
    public Trip updateTotal(Long tripId, Long userId, BigDecimal budget) {
        Trip trip = tripService.getOwned(tripId, userId);
        if (budget != null && budget.signum() < 0) {
            throw new BusinessException(400, "预算不能为负数");
        }
        trip.setBudget(budget);
        return tripRepository.save(trip);
    }
}
