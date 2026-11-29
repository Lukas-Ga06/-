import { get, request } from './client';
import type { TripCity } from '../types/trip';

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

/** 行程城市新增/更新请求；sortOrder 不传时由后端排到末尾 */
export interface TripCityPayload {
  cityName: string;
  cityCode?: string;
  sortOrder?: number;
  startDay?: number;
  endDay?: number;
}

export function listTripCities(tripId: number): Promise<TripCity[]> {
  return request<TripCity[]>({ url: `/trips/${tripId}/cities` });
}

export function createTripCity(tripId: number, payload: TripCityPayload): Promise<TripCity> {
  return request<TripCity>({ url: `/trips/${tripId}/cities`, method: 'post', data: payload });
}

export function updateTripCity(
  tripId: number,
  cityId: number,
  payload: TripCityPayload,
): Promise<TripCity> {
  return request<TripCity>({
    url: `/trips/${tripId}/cities/${cityId}`,
    method: 'put',
    data: payload,
  });
}

export function deleteTripCity(tripId: number, cityId: number): Promise<void> {
  return request<void>({ url: `/trips/${tripId}/cities/${cityId}`, method: 'delete' });
}

/** 全量排序：cityIds 必须恰好覆盖该行程当前全部城市 */
export function reorderTripCities(tripId: number, cityIds: number[]): Promise<TripCity[]> {
  return request<TripCity[]>({
    url: `/trips/${tripId}/cities/order`,
    method: 'put',
    data: { cityIds },
  });
}
