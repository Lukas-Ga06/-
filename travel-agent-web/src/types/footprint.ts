/** 足迹与旅行日记（P1-1）前端契约，字段与后端 FootprintDtos / DiaryDtos 对齐。 */

/** 足迹来源：manual = 手工记录；itinerary = 完成行程项自动生成 */
export type FootprintSource = 'manual' | 'itinerary';

/** 交通方式；取值与后端 Footprint.TRANSPORT_MODES 一致（落库用这组英文 key） */
export type TransportMode = 'flight' | 'train' | 'drive' | 'bus' | 'ship' | 'walk' | 'other';

export const TRANSPORT_MODES: { value: TransportMode; label: string }[] = [
  { value: 'flight', label: '飞机' },
  { value: 'train', label: '火车' },
  { value: 'drive', label: '自驾' },
  { value: 'bus', label: '大巴' },
  { value: 'ship', label: '轮船' },
  { value: 'walk', label: '步行' },
  { value: 'other', label: '其他' },
];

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
  /** 省级全称，口径与 pages/Footprint/provinces.ts 一致（后端按同一名单校验） */
  province?: string | null;
  district?: string | null;
  /** 停留天数（≥1）；行程同步来源没有这份信息，可能为 null */
  stayDays?: number | null;
  /** 同行人数，不含本人；花费合计 = perCapitaCost × (companions + 1) */
  companions?: number | null;
  transportMode?: TransportMode | string | null;
  /** 人均花费；合计 = perCapitaCost × (companions + 1) */
  perCapitaCost?: number | null;
  /** 标签名（V39；后端按名称升序返回，最多 10 个） */
  tags?: string[];
  /** 列表封面缩略图地址（第一张照片的 thumb）；没有照片时为空 */
  coverThumbUrl?: string | null;
}

export interface FootprintPayload {
  tripId?: number | null;
  cityName?: string | null;
  placeName: string;
  latitude?: number | null;
  longitude?: number | null;
  visitedAt: string;
  note?: string | null;
  province?: string | null;
  district?: string | null;
  stayDays?: number | null;
  /** 同行人数，不含本人 */
  companions?: number | null;
  /** 修改时传空串 = 清空；省略/null = 保持原值（新增时空串与 null 都表示未填） */
  transportMode?: TransportMode | '' | null;
  /** 人均花费；合计 = perCapitaCost × (companions + 1) */
  perCapitaCost?: number | null;
  /** 标签名列表：修改时不传 = 保持原样；传空数组 = 清空；单条最多 10 个 */
  tags?: string[] | null;
}

/** 标签联想候选（GET /api/tags）：usageCount = 绑定足迹次数，按它降序排序 */
export interface TagSuggestion {
  id: number;
  name: string;
  usageCount: number;
}

/** 年度足迹数量（GET /api/footprints/years） */
export interface FootprintYearCount {
  year: number;
  count: number;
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

/** 省份分布（GET /api/footprints/stats） */
export interface FootprintProvinceStat {
  province: string;
  footprintCount: number;
  cityCount: number;
}

/** 年度聚合：cost 为估算合计，missingCostCount 为未填人均的条数 */
export interface FootprintYearStat {
  year: number;
  footprintCount: number;
  cost: number;
  missingCostCount: number;
}

/** 交通方式占比：transportMode 为 unset 表示未填（不静默丢样本） */
export interface FootprintTransportStat {
  transportMode: string;
  count: number;
}

/** 足迹统计聚合：里程与花费均为估算，口径见 capability-boundaries §1.6 */
export interface FootprintStatsData {
  footprintCount: number;
  cityCount: number;
  provinceCount: number;
  /** 无坐标、未计入里程的足迹条数 */
  excludedCount: number;
  totalMileageKm: number;
  totalCost: number;
  missingCostCount: number;
  byProvince: FootprintProvinceStat[];
  byYear: FootprintYearStat[];
  byTransport: FootprintTransportStat[];
}

/** 导入方式：dryrun 只预览不写库；skip 跳过重复、逐行容错；overwrite 覆盖重复、失败整体回滚 */
export type ImportMode = 'dryrun' | 'skip' | 'overwrite';

/** 导入报告的逐行错误：row 对 JSON 是数组下标 + 1，对 xlsx 是表头算第 1 行 */
export interface ImportError {
  row: number;
  message: string;
}

/** POST /api/footprints/import 的返回：total 为文件内总条数，其余为本次处理计数 */
export interface ImportReport {
  mode: ImportMode;
  dryRun: boolean;
  total: number;
  created: number;
  updated: number;
  skipped: number;
  errors: ImportError[];
}
