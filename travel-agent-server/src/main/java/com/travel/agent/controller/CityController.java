package com.travel.agent.controller;

import com.travel.agent.dto.ApiResponse;
import com.travel.agent.dto.CityDtos;
import com.travel.agent.service.CitySearchService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 目的地补全：在「新建行程」的目的地输入框里给出内置城市与在线地理编码候选。
 *
 * <p>登录态接口（{@code /api/**} 默认鉴权，不加入白名单）：候选本身不含用户数据，
 * 但不允许匿名刷高德配额。查询串过短时返回空数组而不是 400 —— 输入框每敲一个字都会问一次，
 * 「还没输够」是正常状态，不是客户端错误。
 */
@RestController
@RequestMapping("/api/cities")
@RequiredArgsConstructor
public class CityController {

    private final CitySearchService citySearchService;

    @GetMapping("/search")
    public ApiResponse<List<CityDtos.CitySuggestion>> search(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "" + CitySearchService.DEFAULT_LIMIT) int limit) {
        return ApiResponse.ok(citySearchService.search(q, limit));
    }
}