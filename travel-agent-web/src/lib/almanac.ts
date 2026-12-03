/**
 * 黄历载荷的解析与展示口径（纯函数，单测覆盖）。
 *
 * SSE payload 是外部输入：旧后端、半截数据都可能出现。解析函数只接受能说清「哪一天 + 农历日期」
 * 的结构，其余字段坏一条丢一条（宜/忌不是数组就当空列表），永远不抛异常。
 */
import type { AlmanacInfo } from '../types/almanac';

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** 非空字符串才算有值：空串在界面上等于没写，不能当成日期或来源 */
function text(value: unknown): string | null {
  return typeof value === 'string' && value.trim() !== '' ? value : null;
}

/** 词条只保留非空字符串：不把数字、对象或空串塞进标签列表，也不改写词义 */
function entries(value: unknown): string[] {
  if (!Array.isArray(value)) return [];
  return value.filter((entry): entry is string => typeof entry === 'string' && entry.trim() !== '');
}

/**
 * 解析 SSE 里下发的黄历。
 *
 * 公历日期与农历日期是卡片的身份（缺了既说不清哪一天，也无法展示「农历」），缺失即整块丢弃；
 * `suitable` / `unsuitable` 不是数组时按空列表处理，卡片用「无」明确表达，而不是渲染空壳。
 */
export function parseAlmanacInfo(value: unknown): AlmanacInfo | null {
  if (!isRecord(value)) return null;
  const solarDate = text(value.solarDate);
  const lunarDate = text(value.lunarDate);
  if (!solarDate || !lunarDate) return null;
  return {
    solarDate,
    lunarDate,
    ganzhi: text(value.ganzhi),
    suitable: entries(value.suitable),
    unsuitable: entries(value.unsuitable),
    travelAdvice: text(value.travelAdvice),
    source: text(value.source),
    disclaimer: text(value.disclaimer),
  };
}

const SOLAR_DATE_PATTERN = /^(\d{4})-(\d{2})-(\d{2})$/;

/** 公历日期：`2026-12-03` → `2026年12月3日`；无法识别时原样返回，不编日期 */
export function formatSolarDate(value: string): string {
  const match = SOLAR_DATE_PATTERN.exec(value);
  if (!match) return value;
  return `${match[1]}年${Number(match[2])}月${Number(match[3])}日`;
}
