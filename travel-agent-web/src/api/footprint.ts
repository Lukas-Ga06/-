import { get, getPage, request, type PageResult } from './client';
import type {
  Footprint,
  FootprintPayload,
  FootprintPhoto,
  FootprintStatsData,
  FootprintYearCount,
  ImportMode,
  ImportReport,
  TagSuggestion,
  TravelDiary,
  TravelDiaryPayload,
  TravelDiaryPhoto,
} from '../types/footprint';

export interface FootprintQuery {
  tripId?: number;
  city?: string;
  /** 省级全称（与 pages/Footprint/provinces.ts 同一口径） */
  province?: string;
  /** 到访年份（服务端按年筛选） */
  year?: number;
  /** 关键词：匹配地点名 / 城市 / 备注 */
  keyword?: string;
  /** 标签名（本人词表，服务端忽略大小写等值匹配） */
  tag?: string;
  limit?: number;
  offset?: number;
}

export function listFootprints(query: FootprintQuery = {}): Promise<PageResult<Footprint>> {
  return getPage<Footprint>('/footprints', {
    tripId: query.tripId,
    city: query.city,
    province: query.province,
    year: query.year,
    keyword: query.keyword,
    tag: query.tag,
    limit: query.limit,
    offset: query.offset,
  });
}

/** 标签联想：本人词表按使用频次降序，最多 10 条；keyword 为空时返回最常用的标签 */
export function listTags(keyword?: string): Promise<TagSuggestion[]> {
  return get<TagSuggestion[]>('/tags', keyword ? { keyword } : undefined);
}

/** 删除标签：只解绑足迹，不删足迹 */
export function deleteTag(id: number): Promise<void> {
  return request<void>({ url: `/tags/${id}`, method: 'delete' });
}

/** 有足迹的年份与对应条数，供年度筛选/分组使用 */
export function listFootprintYears(): Promise<FootprintYearCount[]> {
  return get<FootprintYearCount[]>('/footprints/years');
}

export function createFootprint(payload: FootprintPayload): Promise<Footprint> {
  return request<Footprint>({ url: '/footprints', method: 'post', data: payload });
}

export function updateFootprint(
  id: number,
  payload: Partial<FootprintPayload>,
): Promise<Footprint> {
  return request<Footprint>({ url: `/footprints/${id}`, method: 'put', data: payload });
}

export function deleteFootprint(id: number): Promise<void> {
  return request<void>({ url: `/footprints/${id}`, method: 'delete' });
}

/** 把一条已到访的行程项同步成足迹（按 user + item 幂等） */
export function footprintFromItinerary(itemId: number): Promise<Footprint> {
  return request<Footprint>({ url: `/footprints/from-itinerary/${itemId}`, method: 'post' });
}

export function listFootprintPhotos(footprintId: number): Promise<FootprintPhoto[]> {
  return request<FootprintPhoto[]>({ url: `/footprints/${footprintId}/photos` });
}

export function uploadFootprintPhoto(footprintId: number, file: File): Promise<FootprintPhoto> {
  const form = new FormData();
  form.append('file', file);
  return request<FootprintPhoto>({
    url: `/footprints/${footprintId}/photos`,
    method: 'post',
    data: form,
  });
}

export function deleteFootprintPhoto(id: number): Promise<void> {
  return request<void>({ url: `/footprint-photos/${id}`, method: 'delete' });
}

export function listDiaries(
  query: {
    tripId?: number;
    footprintId?: number;
    limit?: number;
    offset?: number;
  } = {},
): Promise<PageResult<TravelDiary>> {
  return getPage<TravelDiary>('/diaries', query);
}

export function createDiary(payload: TravelDiaryPayload): Promise<TravelDiary> {
  return request<TravelDiary>({ url: '/diaries', method: 'post', data: payload });
}

export function updateDiary(
  id: number,
  payload: Partial<TravelDiaryPayload>,
): Promise<TravelDiary> {
  return request<TravelDiary>({ url: `/diaries/${id}`, method: 'put', data: payload });
}

export function deleteDiary(id: number): Promise<void> {
  return request<void>({ url: `/diaries/${id}`, method: 'delete' });
}

export function listDiaryPhotos(diaryId: number): Promise<TravelDiaryPhoto[]> {
  return request<TravelDiaryPhoto[]>({ url: `/diaries/${diaryId}/photos` });
}

export function uploadDiaryPhoto(diaryId: number, file: File): Promise<TravelDiaryPhoto> {
  const form = new FormData();
  form.append('file', file);
  return request<TravelDiaryPhoto>({
    url: `/diaries/${diaryId}/photos`,
    method: 'post',
    data: form,
  });
}

export function deleteDiaryPhoto(id: number): Promise<void> {
  return request<void>({ url: `/diary-photos/${id}`, method: 'delete' });
}

/** 原图/缩略图地址：<img> 不能自定义请求头，带上 media-read 短期票据（地址已带查询参数时用 & 续接） */
export function footprintPhotoSrc(photo: { url: string }, ticket: string | null): string {
  if (!ticket) return photo.url;
  const separator = photo.url.includes('?') ? '&' : '?';
  return `${photo.url}${separator}ticket=${encodeURIComponent(ticket)}`;
}

/** 足迹统计聚合（M3）：指标卡 + 省份/年度/交通 + 里程；命名避开本地纯函数 footprintStats */
export function getFootprintStats(): Promise<FootprintStatsData> {
  return request<FootprintStatsData>({ url: '/footprints/stats' });
}

export type FootprintExportFormat = 'json' | 'xlsx';

/**
 * 导出地址必须是同源直链：浏览器下载时自动带 httpOnly Cookie，前端不碰文件内容。
 * 已知代价：登录态失效时浏览器会直接打开/下载 401 的 JSON 错误体而不是页面提示，
 * 这是「直链 + Cookie」的取舍，不要改成 axios 拉 blob。
 */
export function footprintExportUrl(format: FootprintExportFormat): string {
  return `/api/footprints/export?format=${format}`;
}

/** 导入足迹：multipart 文件 + mode 查询参数；dryrun 只预览，skip/overwrite 才写库 */
export function importFootprints(file: File, mode: ImportMode): Promise<ImportReport> {
  const form = new FormData();
  form.append('file', file);
  return request<ImportReport>({
    url: '/footprints/import',
    method: 'post',
    params: { mode },
    data: form,
  });
}
