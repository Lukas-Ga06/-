import { get, request } from './client';
import type { PlaceSuggestion, TripPlace } from '../types/trip';

/** 新增地点请求：坐标是 WGS-84；source 由服务端归一，前端只传 amap/manual */
export interface TripPlacePayload {
  tripCityId?: number;
  poiId?: string;
  name: string;
  address?: string;
  latitude?: number;
  longitude?: number;
  note?: string;
  source?: string;
}

export function listTripPlaces(tripId: number, cityId?: number): Promise<TripPlace[]> {
  return get<TripPlace[]>(`/trips/${tripId}/places`, { cityId });
}

/**
 * 高德地点搜索。关键词不足 2 字或后端未配置高德时返回空数组，
 * 调用方据此退回手工录入，不把空结果当成错误。
 */
export function searchPlaces(q: string, city?: string, limit = 10): Promise<PlaceSuggestion[]> {
  return get<PlaceSuggestion[]>('/places/search', { q, city, limit });
}

export function createTripPlace(tripId: number, payload: TripPlacePayload): Promise<TripPlace> {
  return request<TripPlace>({ url: `/trips/${tripId}/places`, method: 'post', data: payload });
}

export function deleteTripPlace(placeId: number): Promise<void> {
  return request<void>({ url: `/places/${placeId}`, method: 'delete' });
}
