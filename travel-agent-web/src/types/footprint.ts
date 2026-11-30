/** 足迹与旅行日记（P1-1）前端契约，字段与后端 FootprintDtos / DiaryDtos 对齐。 */

/** 足迹来源：manual = 手工记录；itinerary = 完成行程项自动生成 */
export type FootprintSource = 'manual' | 'itinerary';

export interface Footprint {
  id: number;
  tripId?: number | null;
  itineraryItemId?: number | null;
  cityName?: string | null;
  placeName: string;
  latitude?: number | null;
  longitude?: number | null;
  /** ISO-8601 到访时间 */
  visitedAt: string;
  note?: string | null;
  source?: FootprintSource | string | null;
  createdAt?: string | null;
  photoCount?: number;
}

export interface FootprintPayload {
  tripId?: number | null;
  cityName?: string | null;
  placeName: string;
  latitude?: number | null;
  longitude?: number | null;
  visitedAt: string;
  note?: string | null;
}

/** 足迹照片；url 已带 /raw，读取时还需短期 media-read 票据 */
export interface FootprintPhoto {
  id: number;
  footprintId: number;
  originalName?: string | null;
  contentType?: string | null;
  sizeBytes?: number | null;
  sortOrder?: number | null;
  createdAt?: string | null;
  url: string;
  /** 缩略图地址（长边 480）；照片墙优先用它，缺失时服务端按需生成 */
  thumbUrl?: string | null;
}

export interface TravelDiary {
  id: number;
  tripId?: number | null;
  footprintId?: number | null;
  /** yyyy-MM-dd */
  diaryDate: string;
  content: string;
  createdAt?: string | null;
  photoCount?: number;
}

export interface TravelDiaryPayload {
  tripId?: number | null;
  footprintId?: number | null;
  diaryDate: string;
  content: string;
}

export interface TravelDiaryPhoto {
  id: number;
  diaryId: number;
  originalName?: string | null;
  contentType?: string | null;
  sizeBytes?: number | null;
  sortOrder?: number | null;
  createdAt?: string | null;
  url: string;
}
