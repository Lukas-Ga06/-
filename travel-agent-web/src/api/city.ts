import { get } from './client';

/**
 * 目的地补全候选来源：
 * - `builtin`：内置城市目录（旅行目录城市 + 城市图集）；
 * - `amap`：在线地理编码补充，只有内置没命中且后端配置了高德 Key 时才会出现。
 */
export type CitySuggestionSource = 'builtin' | 'amap';

/** 一条目的地补全候选（对应 GET /api/cities/search 的 data 元素） */
export interface CitySuggestion {
  /** 城市名，后端已去掉「市/地区/特别行政区」等后缀，可直接写回目的地 */
  name: string;
  /** 纬度（WGS-84）；内置候选不带坐标，为 null */
  lat: number | null;
  /** 经度（WGS-84）；内置候选不带坐标，为 null */
  lng: number | null;
  source: CitySuggestionSource;
}

/** 后端契约：默认 8 条、上限 20 条 */
export const CITY_SEARCH_LIMIT = 8;

/**
 * 按关键词补全城市（自由输入目的地用）。
 *
 * <p>关键词不足 2 个字符时后端直接返回空数组而不是报错，
 * 因此调用方不需要先判长度，按正常请求处理即可。
 */
export function searchCities(
  q: string,
  limit: number = CITY_SEARCH_LIMIT,
): Promise<CitySuggestion[]> {
  return get<CitySuggestion[]>('/cities/search', { q, limit });
}
