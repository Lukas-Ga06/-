/**
 * 交通对比载荷（SSE `plan_update` / `confirmation` 事件里的 `transport` 字段）。
 *
 * 字段口径来自后端 `TransportCompareResult`（`docs/api/openapi.json` 同名 schema）。
 * 这里是**消费侧契约**：后端新增未知的 provider、状态或交通方式时，
 * `lib/transport.ts` 的解析函数只保留能识别的部分，未知值不硬塞进 UI。
 */

/** 外部数据源一次查询的状态，词表与后端 `ProviderState.tag()` 一致 */
export type ProviderStateTag =
  'not_configured' | 'not_called' | 'available' | 'no_results' | 'unavailable' | 'error';

/** 单个 provider 的状态行：`train` / `driving` / `flight`（后端新增 provider 时按未知处理） */
export interface ProviderStatus {
  provider: string;
  /** {@link ProviderStateTag} 之一；未知状态由前端展示为「状态未知」 */
  status: string;
  /** 失败原因或补充说明；成功且无补充时为 null */
  hint?: string | null;
}

/** 火车、航班与自驾进入对比；其他值不解析，避免把未知交通方式画成空行 */
export type TransportType = 'train' | 'driving' | 'flight';

export interface TransportOption {
  type: TransportType;
  /** 火车是车次号，航班是航班号（如 `MU5101`），自驾是「出发 → 到达 自驾」 */
  name: string;
  /** 火车是出发/到达站名，航班是出发/到达机场名；自驾为 null */
  fromStation?: string | null;
  toStation?: string | null;
  /** 火车/航班专有：到发时刻文本（后端原样透传，不在前端重算） */
  departTime?: string | null;
  arriveTime?: string | null;
  durationMinutes?: number | null;
  /**
   * 估算总价（元）：火车 = 二等座单价 × 人数，自驾 = 油费 + 过路费（过路费不可用时只含油费）。
   * 航班不提供票价（null）——本阶段不接票价比价，不能显示成 ¥0。
   * 口径不在这里，必须连同 {@link costDescription} 一起展示。
   */
  estimatedCost?: number | null;
  /** 费用口径说明：席别、余票、油费估算参数、是否含过路费、航班状态/准点率——UI 必须原样展示 */
  costDescription?: string | null;
  /** 自驾专有：驾车距离（km） */
  distanceKm?: number | null;
  /** 数据来源：`mcp-train12306` / `amap` / `mcp-variflight` */
  dataSource: string;
  available: boolean;
  unavailableReason?: string | null;
  /** 该条数据的查询时间，前端据此展示时效 */
  queriedAt?: string | null;
}

export interface TransportCompareResult {
  departure: string;
  destination: string;
  /** 出行日期（`YYYY-MM-DD`） */
  travelDate: string;
  /** 人数：火车总价已按人数计算，自驾费用口径见 costDescription；航班不受人数影响 */
  passengers?: number;
  options: TransportOption[];
  train?: ProviderStatus | null;
  driving?: ProviderStatus | null;
  /** 航班侧状态；旧后端不返回（缺失即不渲染航班分区） */
  flight?: ProviderStatus | null;
  /** 本次对比的查询时间；各侧各自的时间见 options[].queriedAt */
  queriedAt?: string | null;
}
