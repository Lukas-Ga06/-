package com.travel.agent.dto;

/**
 * 目的地补全：内置城市目录 + 在线地理编码的候选列表。
 *
 * <p>这是「自由输入目的地」的读契约，不落库：候选只在输入框里供选择，
 * 选中后仍以纯文本写回行程表单，因此没有对应的实体或迁移。
 */
public class CityDtos {

    /** 候选来自内置城市目录（TravelCatalogService 城市 + CityAtlas 图集） */
    public static final String SOURCE_BUILTIN = "builtin";

    /** 候选由在线地理编码补充（高德，仅在内置未命中时出现） */
    public static final String SOURCE_AMAP = "amap";

    /**
     * 一条补全候选。
     *
     * @param name   城市名（已剥「市/地区/自治州/特别行政区」后缀，可直接写回目的地输入框）
     * @param lat    纬度（WGS-84）；内置候选不带坐标，为 null
     * @param lng    经度（WGS-84）；内置候选不带坐标，为 null
     * @param source {@link #SOURCE_BUILTIN} 或 {@link #SOURCE_AMAP}
     */
    public record CitySuggestion(String name, Double lat, Double lng, String source) {
    }
}