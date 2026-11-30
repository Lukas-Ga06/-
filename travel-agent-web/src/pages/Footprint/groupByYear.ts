import dayjs from 'dayjs';
import type { Footprint } from '../../types/footprint';

export interface FootprintYearGroup {
  year: number;
  items: Footprint[];
  cities: string[];
  provinces: string[];
  stayDays: number;
  cost: number;
  missingCostCount: number;
  missingStayDaysCount: number;
}

/** trim 后非空才计入，按首次出现顺序去重 */
function pushDistinct(list: string[], value: string | null | undefined): void {
  const trimmed = value?.trim();
  if (trimmed && !list.includes(trimmed)) list.push(trimmed);
}

/** 花费合计按组合计后收敛浮点尾巴：0.1 + 0.2 不应显示成 0.30000000000000004 */
function roundToCent(value: number): number {
  return Math.round(value * 100) / 100;
}

/** 足迹按到访年份聚合：年份倒序，组内保持输入顺序（列表接口已按到访时间倒序） */
export function groupByYear(items: readonly Footprint[]): FootprintYearGroup[] {
  const groups = new Map<number, FootprintYearGroup>();

  for (const item of items) {
    const year = dayjs(item.visitedAt).year();
    const group = groups.get(year) ?? {
      year,
      items: [],
      cities: [],
      provinces: [],
      stayDays: 0,
      cost: 0,
      missingCostCount: 0,
      missingStayDaysCount: 0,
    };

    group.items.push(item);
    pushDistinct(group.cities, item.cityName);
    pushDistinct(group.provinces, item.province);

    // 缺停留天数不补 1：只累加已填写的值，缺失单独计数
    if (item.stayDays == null) {
      group.missingStayDaysCount += 1;
    } else {
      group.stayDays += item.stayDays;
    }

    if (item.perCapitaCost == null) {
      group.missingCostCount += 1;
    } else {
      // 合计 = 人均 × (同行 + 1)；同行人数缺失按独自计，不猜额外人数
      group.cost += item.perCapitaCost * ((item.companions ?? 0) + 1);
    }

    groups.set(year, group);
  }

  return [...groups.values()]
    .map((group) => ({ ...group, cost: roundToCent(group.cost) }))
    .sort((a, b) => b.year - a.year);
}
