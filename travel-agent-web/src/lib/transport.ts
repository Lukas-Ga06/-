/**
 * 交通对比载荷的解析与展示口径（纯函数，单测覆盖）。
 *
 * 两件事：
 * 1. **边界校验**：SSE payload 是外部输入，`plan_update.transport` / `confirmation.transport`
 *    都可能是旧后端、半截数据或未知枚举。解析函数只接受能识别的结构，坏数据丢该条而不是整块崩。
 * 2. **展示口径**：状态词表、来源名、时长/时间/金额格式统一在这里，组件只负责排版。
 */
import type {
  ProviderStateTag,
  ProviderStatus,
  TransportCompareResult,
  TransportOption,
} from '../types/transport';

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** 非空字符串才算有值：空串在界面上等于没写，不能当成来源名或站名 */
function text(value: unknown): string | null {
  return typeof value === 'string' && value.trim() !== '' ? value : null;
}

function parseProviderStatus(value: unknown): ProviderStatus | null {
  if (!isRecord(value)) return null;
  const provider = text(value.provider);
  const status = text(value.status);
  if (!provider || !status) return null;
  return { provider, status, hint: text(value.hint) };
}

function parseOption(value: unknown): TransportOption | null {
  if (!isRecord(value)) return null;
  // 只认这三种交通方式：未知类型没有对应的展示结构，硬画会变成一行空白
  if (value.type !== 'train' && value.type !== 'driving' && value.type !== 'flight') return null;
  const name = text(value.name);
  const dataSource = text(value.dataSource);
  if (!name || !dataSource || typeof value.available !== 'boolean') return null;
  const durationMinutes =
    typeof value.durationMinutes === 'number' && Number.isFinite(value.durationMinutes)
      ? value.durationMinutes
      : null;
  const estimatedCost =
    typeof value.estimatedCost === 'number' && Number.isFinite(value.estimatedCost)
      ? value.estimatedCost
      : null;
  const distanceKm =
    typeof value.distanceKm === 'number' && Number.isFinite(value.distanceKm)
      ? value.distanceKm
      : null;
  return {
    type: value.type,
    name,
    fromStation: text(value.fromStation),
    toStation: text(value.toStation),
    departTime: text(value.departTime),
    arriveTime: text(value.arriveTime),
    durationMinutes,
    estimatedCost,
    costDescription: text(value.costDescription),
    distanceKm,
    dataSource,
    available: value.available,
    unavailableReason: text(value.unavailableReason),
    queriedAt: text(value.queriedAt),
  };
}

/**
 * 解析 SSE 里下发的交通对比。
 *
 * 核心三元组（出发地 / 目的地 / 出行日期）缺失时整块丢弃：没有它们卡片既说不清「从哪到哪」，
 * 也无法判断数据对应哪一天。单条选项结构不完整只丢该条，其余选项照常展示。
 */
export function parseTransportCompareResult(value: unknown): TransportCompareResult | null {
  if (!isRecord(value)) return null;
  const departure = text(value.departure);
  const destination = text(value.destination);
  const travelDate = text(value.travelDate);
  if (!departure || !destination || !travelDate) return null;
  const passengers =
    typeof value.passengers === 'number' &&
    Number.isInteger(value.passengers) &&
    value.passengers > 0
      ? value.passengers
      : undefined;
  const options = Array.isArray(value.options)
    ? value.options.map(parseOption).filter((option): option is TransportOption => option !== null)
    : [];
  return {
    departure,
    destination,
    travelDate,
    passengers,
    options,
    train: parseProviderStatus(value.train),
    driving: parseProviderStatus(value.driving),
    flight: parseProviderStatus(value.flight),
    queriedAt: text(value.queriedAt),
  };
}

/* ==================== 状态词表 ==================== */

export type ProviderTone = 'ok' | 'info' | 'warn' | 'danger' | 'muted';

export interface ProviderStateView {
  label: string;
  tone: ProviderTone;
  /** 后端没有 hint 时的兜底说明：状态本身就要能解释「这次发生了什么」 */
  hint: string;
}

const PROVIDER_STATE_META: Record<ProviderStateTag, ProviderStateView> = {
  not_configured: {
    label: '未配置',
    tone: 'muted',
    hint: '没有配置这个数据源，本次没有调用',
  },
  not_called: {
    label: '本次未调用',
    tone: 'muted',
    hint: '数据源已配置，但这次没有发起查询',
  },
  available: {
    label: '已查询',
    tone: 'ok',
    hint: '本次已从真实数据源取回结果',
  },
  no_results: {
    label: '无结果',
    tone: 'info',
    hint: '查询成功，但没有符合条件的选项',
  },
  unavailable: {
    label: '不可用',
    tone: 'warn',
    hint: '服务超时、限流或被熔断，本次没有取到数据',
  },
  error: {
    label: '出错',
    tone: 'danger',
    hint: '数据源返回了无法解析的内容或参数错误',
  },
};

const UNKNOWN_PROVIDER_STATE: ProviderStateView = {
  label: '状态未知',
  tone: 'muted',
  hint: '后端未上报可识别的状态',
};

/** 状态字符串 → 展示口径；未知状态不猜（不把新状态当成成功或失败） */
export function providerStateView(status: string | null | undefined): ProviderStateView {
  if (status && status in PROVIDER_STATE_META) {
    return PROVIDER_STATE_META[status as ProviderStateTag];
  }
  return UNKNOWN_PROVIDER_STATE;
}

/** provider 标识 → 中文名；未知 provider 原样展示，便于排查配置 */
export function providerLabel(provider: string): string {
  switch (provider) {
    case 'train':
      return '火车';
    case 'driving':
      return '自驾';
    case 'flight':
      return '航班';
    default:
      return provider;
  }
}

/** 数据来源 → 用户可读的来源说明（第三方来源必须写出「托管」性质） */
export function dataSourceLabel(source: string): string {
  switch (source) {
    case 'mcp-train12306':
      return '12306（第三方托管镜像）';
    case 'amap':
      return '高德地图';
    case 'mcp-variflight':
      return '飞常准（航班动态）';
    default:
      return source;
  }
}

/** 卡片里需要展示状态的 provider 列表（火车 → 航班 → 自驾；缺失的一侧不占位） */
export function providersOf(compare: TransportCompareResult): ProviderStatus[] {
  return [compare.train, compare.flight, compare.driving].filter(
    (provider): provider is ProviderStatus => provider != null,
  );
}

/* ==================== 展示格式 ==================== */

const TRAVEL_DATE_PATTERN = /^(\d{4})-(\d{2})-(\d{2})$/;

/** 出行日期：`2026-12-20` → `12月20日`；无法识别的格式原样返回，不编日期 */
export function formatTravelDate(value: string | null | undefined): string {
  if (!value) return '';
  const match = TRAVEL_DATE_PATTERN.exec(value);
  if (!match) return value;
  return `${Number(match[2])}月${Number(match[3])}日`;
}

/** 时长：分钟数 → `45 分钟` / `3 小时 12 分`；非法或非正数返回空串 */
export function formatDuration(minutes: number | null | undefined): string {
  if (typeof minutes !== 'number' || !Number.isFinite(minutes) || minutes <= 0) return '';
  const total = Math.round(minutes);
  if (total < 60) return `${total} 分钟`;
  const hours = Math.floor(total / 60);
  const rest = total % 60;
  return rest === 0 ? `${hours} 小时` : `${hours} 小时 ${rest} 分`;
}

/** 金额：整数不带小数点，估算值保留一位（不把 322.5 显示成 323，也不显示 322.50） */
export function formatMoney(value: number | null | undefined): string {
  if (typeof value !== 'number' || !Number.isFinite(value)) return '';
  return Number.isInteger(value) ? String(value) : String(Number(value.toFixed(1)));
}

const pad2 = (value: number) => String(value).padStart(2, '0');

/** 查询时间：ISO → 本地 `MM-DD HH:mm`；缺失或非法返回空串（不拿当前时间伪装） */
export function formatClock(iso: string | null | undefined): string {
  if (!iso) return '';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return '';
  return `${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${pad2(date.getHours())}:${pad2(
    date.getMinutes(),
  )}`;
}

/* ==================== 折叠摘要 ==================== */

/**
 * 确认弹窗折叠头的一行摘要。
 *
 * 只写能确定的事实：火车按「趟数 + 最低总价」概括，航班按「班数」概括（不含票价），
 * 自驾按「历时 + 估算费用」概括；拿不到的一侧明确说「本次无可用车次 / 不可用」，
 * 不拿 0 元或「暂无」含糊过去。旧载荷没有 flight 状态时不加航班段。
 */
export function transportSummaryText(compare: TransportCompareResult): string {
  const trainOptions = compare.options.filter((option) => option.type === 'train');
  const flightOptions = compare.options.filter((option) => option.type === 'flight');
  const driving = compare.options.find((option) => option.type === 'driving');
  const trainCosts = trainOptions
    .map((option) => option.estimatedCost)
    .filter((cost): cost is number => typeof cost === 'number' && Number.isFinite(cost));
  const cheapest = trainCosts.length > 0 ? Math.min(...trainCosts) : null;
  const trainText =
    trainOptions.length > 0
      ? `火车 ${trainOptions.length} 趟${cheapest != null ? `（¥${formatMoney(cheapest)} 起）` : ''}`
      : '火车本次无可用车次';
  const flightText =
    compare.flight == null
      ? null
      : flightOptions.length > 0
        ? `航班 ${flightOptions.length} 班`
        : compare.flight.status === 'not_called'
          ? '航班本次未查询'
          : compare.flight.status === 'no_results'
            ? '航班本次无直飞'
            : compare.flight.status === 'not_configured'
              ? '航班未配置'
              : '航班本次不可用';
  const drivingText = driving
    ? `自驾${driving.durationMinutes ? ` ${formatDuration(driving.durationMinutes)}` : ''}${
        driving.estimatedCost != null ? ` ¥${formatMoney(driving.estimatedCost)}` : ''
      }`
    : '自驾本次不可用';
  const date = formatTravelDate(compare.travelDate);
  return `${compare.departure} → ${compare.destination}${date ? ` · ${date}` : ''} · ${trainText}${
    flightText ? ` / ${flightText}` : ''
  } / ${drivingText}`;
}
