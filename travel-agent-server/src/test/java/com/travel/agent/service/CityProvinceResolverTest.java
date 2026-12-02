package com.travel.agent.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.entity.Footprint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 城市 → 省份白名单：只认人工核对过的确定性映射，不模糊匹配、不猜省份。
 */
class CityProvinceResolverTest {

    private final CityProvinceResolver resolver = new CityProvinceResolver(new ObjectMapper());

    @BeforeEach
    void setUp() {
        resolver.load();
    }

    @Test
    @DisplayName("精确命中：直辖市、省会、首府；「市」后缀回退")
    void resolvesKnownCities() {
        assertThat(resolver.resolve("北京")).isEqualTo("北京市");
        assertThat(resolver.resolve("北京市")).isEqualTo("北京市");
        assertThat(resolver.resolve("杭州")).isEqualTo("浙江省");
        assertThat(resolver.resolve("杭州市")).isEqualTo("浙江省");
        assertThat(resolver.resolve("乌鲁木齐")).isEqualTo("新疆维吾尔自治区");
        assertThat(resolver.resolve(" 杭州 ")).isEqualTo("浙江省");
    }

    @Test
    @DisplayName("未收录、有歧义、空值一律 null：不做模糊匹配，也不从「市」以外的后缀猜")
    void unknownCitiesStayNull() {
        assertThat(resolver.resolve("古镇")).isNull();
        assertThat(resolver.resolve("朝阳")).isNull();
        assertThat(resolver.resolve("吉林")).isNull();
        assertThat(resolver.resolve("市")).isNull();
        assertThat(resolver.resolve(null)).isNull();
        assertThat(resolver.resolve("")).isNull();
        assertThat(resolver.resolve("   ")).isNull();
    }

    @Test
    @DisplayName("参照数据里每个 value 都是 Footprint.PROVINCES 的 34 个全称之一")
    void allValuesAreValidProvinces() throws Exception {
        Map<String, String> data;
        try (InputStream in = new ClassPathResource("data/city-provinces.json").getInputStream()) {
            data = new ObjectMapper().readValue(in, new TypeReference<>() {
            });
        }
        assertThat(data).isNotEmpty();
        assertThat(data.values()).allMatch(Footprint.PROVINCES::contains);
    }
}