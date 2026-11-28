package com.travel.agent.service;

import com.travel.agent.config.AmapProperties;
import com.travel.agent.dto.CityDtos;
import com.travel.agent.model.CityCatalog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link CitySearchService} 的补全规则与降级语义。
 *
 * <p>用替身覆盖 test profile 走不到的在线路径（Key 为空）：本类不触网、不启动 Spring 上下文。
 */
class CitySearchServiceTest {

    private final TravelCatalogService catalogService = mock(TravelCatalogService.class);
    private final CityGeoLocator geoLocator = mock(CityGeoLocator.class);
    private final AmapProperties amapProperties = mock(AmapProperties.class);

    private CitySearchService service() {
        return new CitySearchService(catalogService, geoLocator, amapProperties);
    }

    private static CityCatalog city(String name) {
        return new CityCatalog(name, List.of(), List.of(), List.of());
    }

    @Test
    @DisplayName("内置匹配：前缀优先于包含，按归一化名去重（图集与目录同名只出现一次）")
    void builtinPrefixComesFirstAndDedupes() {
        // 杭州同时存在于目录与图集；杭州湾只在目录里，且是「杭州」的包含命中
        when(catalogService.cities()).thenReturn(List.of(city("杭州"), city("杭州湾")));
        when(amapProperties.usable()).thenReturn(false);

        List<CityDtos.CitySuggestion> result = service().search("杭州", 8);

        assertThat(result).extracting(CityDtos.CitySuggestion::name)
                .containsExactly("杭州", "杭州湾");
        assertThat(result).extracting(CityDtos.CitySuggestion::source)
                .containsOnly(CityDtos.SOURCE_BUILTIN);
        assertThat(result).allSatisfy(suggestion -> {
            assertThat(suggestion.lat()).isNull();
            assertThat(suggestion.lng()).isNull();
        });
    }

    @Test
    @DisplayName("归一化：带「市」后缀的查询与不带后缀等价，返回名不带后缀")
    void queryIsNormalized() {
        when(catalogService.cities()).thenReturn(List.of());
        when(amapProperties.usable()).thenReturn(false);

        List<CityDtos.CitySuggestion> result = service().search(" 杭州市 ", 8);

        assertThat(result).extracting(CityDtos.CitySuggestion::name).containsExactly("杭州");
    }

    @Test
    @DisplayName("查询过短不查目录：null / 空白 / 单字都返回空列表")
    void shortQuerySkipsLookup() {
        CitySearchService service = service();

        assertThat(service.search(null, 8)).isEmpty();
        assertThat(service.search("   ", 8)).isEmpty();
        assertThat(service.search("杭", 8)).isEmpty();

        verifyNoInteractions(catalogService, geoLocator, amapProperties);
    }

    @Test
    @DisplayName("limit 收敛：0/负数按 1 条，超过上限按 20 条")
    void limitIsClamped() {
        List<CityCatalog> cities = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            cities.add(city("城测" + i));
        }
        when(catalogService.cities()).thenReturn(cities);
        when(amapProperties.usable()).thenReturn(false);
        CitySearchService service = service();

        assertThat(service.search("城测", 999)).hasSize(CitySearchService.MAX_LIMIT);
        assertThat(service.search("城测", 0)).hasSize(1);
        assertThat(service.search("城测", -3)).hasSize(1);
    }

    @Test
    @DisplayName("内置未命中且高德可用：追加一条 source=amap 的候选，并缓存结果不重复外呼")
    void onlineSuggestionIsAppendedAndCached() {
        when(catalogService.cities()).thenReturn(List.of());
        when(amapProperties.usable()).thenReturn(true);
        when(geoLocator.locateCityViaAmap("香港")).thenReturn(new double[]{22.3193, 114.1694});
        CitySearchService service = service();

        List<CityDtos.CitySuggestion> first = service.search("香港", 8);
        List<CityDtos.CitySuggestion> second = service.search("香港", 8);

        assertThat(first).singleElement().satisfies(suggestion -> {
            assertThat(suggestion.name()).isEqualTo("香港");
            assertThat(suggestion.source()).isEqualTo(CityDtos.SOURCE_AMAP);
            assertThat(suggestion.lat()).isEqualTo(22.3193);
            assertThat(suggestion.lng()).isEqualTo(114.1694);
        });
        // 第二次命中 10 分钟内存缓存：同一个 key 不重复外呼
        assertThat(second).isEqualTo(first);
        verify(geoLocator, times(1)).locateCityViaAmap("香港");
    }

    @Test
    @DisplayName("内置已命中同城时不再联网：不会出现两条同名候选")
    void onlineIsSkippedWhenBuiltinHit() {
        when(catalogService.cities()).thenReturn(List.of());
        when(amapProperties.usable()).thenReturn(true);
        CitySearchService service = service();

        assertThat(service.search("杭州", 8)).extracting(CityDtos.CitySuggestion::name)
                .containsExactly("杭州");

        verify(geoLocator, never()).locateCityViaAmap(anyString());
    }

    @Test
    @DisplayName("高德失败 fail-soft：异常只降级为内置结果，不向外抛错")
    void onlineFailureFallsBackToBuiltin() {
        when(catalogService.cities()).thenReturn(List.of(city("杭州")));
        when(amapProperties.usable()).thenReturn(true);
        // 高德可用但解析失败：内置命中「杭州」之后仍会尝试在线补一条，异常必须被吞掉
        when(geoLocator.locateCityViaAmap("杭州西")).thenThrow(new IllegalStateException("amap down"));
        CitySearchService service = service();

        List<CityDtos.CitySuggestion> result = service.search("杭州西", 8);

        assertThat(result).extracting(CityDtos.CitySuggestion::name).containsExactly("杭州");
        assertThat(result).extracting(CityDtos.CitySuggestion::source)
                .containsOnly(CityDtos.SOURCE_BUILTIN);
    }

    @Test
    @DisplayName("未配置高德 Key：只返回内置结果，且不触发任何在线定位")
    void onlineIsSkippedWhenAmapNotConfigured() {
        when(catalogService.cities()).thenReturn(List.of());
        when(amapProperties.usable()).thenReturn(false);
        CitySearchService service = service();

        assertThat(service.search("香港", 8)).isEmpty();

        verify(geoLocator, never()).locateCityViaAmap(anyString());
    }
}