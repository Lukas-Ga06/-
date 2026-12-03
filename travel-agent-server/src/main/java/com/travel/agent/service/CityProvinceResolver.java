package com.travel.agent.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.entity.Footprint;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 城市 → 省级行政区全称的白名单解析（足迹的 province 自动补全只认它）。
 *
 * <p>为什么是白名单而不是模糊匹配：province 直接进统计聚合与省份地图着色，
 * 猜错比留空更糟。这里只收录人工核对过的确定性映射，不从区县名或景点名反推；
 * 城市名不在表里就返回 null，调用方保持「未填」。
 */
@Component
@RequiredArgsConstructor
public class CityProvinceResolver {

    private final ObjectMapper objectMapper;

    private Map<String, String> cityProvinces = Map.of();

    @PostConstruct
    public void load() {
        Map<String, String> loaded;
        try {
            loaded = objectMapper.readValue(
                    new ClassPathResource("data/city-provinces.json").getInputStream(),
                    new TypeReference<Map<String, String>>() {
                    });
        } catch (Exception e) {
            // 参照数据是自动补省的唯一依据：缺了宁可启动失败，也不要静默退化成「永不补省」
            throw new IllegalStateException("加载城市-省份参照数据失败", e);
        }
        if (!Footprint.PROVINCES.containsAll(loaded.values())) {
            // 取值越界说明数据被改坏了：解析结果会直接写进足迹，不能在运行时才发现
            throw new IllegalStateException("城市-省份参照数据含非 34 个省级行政区全称");
        }
        cityProvinces = Map.copyOf(loaded);
    }

    /**
     * 精确匹配城市名；「北京市」这类带「市」后缀的写法回退到去掉后缀的键。
     * 空串 / null / 未收录城市一律返回 null（不猜省份）。
     */
    public String resolve(String cityName) {
        if (cityName == null || cityName.isBlank()) {
            return null;
        }
        String name = cityName.trim();
        String province = cityProvinces.get(name);
        if (province != null) {
            return province;
        }
        if (name.length() > 1 && name.endsWith("市")) {
            return cityProvinces.get(name.substring(0, name.length() - 1));
        }
        return null;
    }
}