import { describe, expect, it } from 'vitest';
import { groupByYear } from './groupByYear';
import type { Footprint } from '../../types/footprint';

function footprint(patch: Partial<Footprint> = {}): Footprint {
  return {
    id: 1,
    placeName: '西湖',
    visitedAt: '2025-05-01T10:00:00',
    ...patch,
  };
}

describe('groupByYear', () => {
  it('按年份倒序分组，组内保持输入顺序', () => {
    const groups = groupByYear([
      footprint({ id: 1, visitedAt: '2025-03-01T09:00:00' }),
      footprint({ id: 2, visitedAt: '2026-01-20T09:00:00' }),
      footprint({ id: 3, visitedAt: '2025-11-02T18:30:00' }),
    ]);

    expect(groups.map((group) => group.year)).toEqual([2026, 2025]);
    expect(groups[0].items.map((item) => item.id)).toEqual([2]);
    expect(groups[1].items.map((item) => item.id)).toEqual([1, 3]);
  });

  it('城市与省份 trim 后去重，保持首次出现顺序', () => {
    const [group] = groupByYear([
      footprint({ id: 1, cityName: ' 上海 ', province: '上海市' }),
      footprint({ id: 2, cityName: '上海', province: '上海市' }),
      footprint({ id: 3, cityName: '杭州', province: '浙江省' }),
      footprint({ id: 4, cityName: null, province: '  ' }),
      footprint({ id: 5, cityName: '' }),
    ]);

    expect(group.cities).toEqual(['上海', '杭州']);
    expect(group.provinces).toEqual(['上海市', '浙江省']);
  });

  it('花费合计 = 人均 × (同行 + 1)，同行缺失按独自计', () => {
    const [group] = groupByYear([
      footprint({ id: 1, companions: 0, perCapitaCost: 800 }),
      footprint({ id: 2, companions: 2, perCapitaCost: 300 }),
      footprint({ id: 3, companions: null, perCapitaCost: 500 }),
    ]);

    expect(group.cost).toBe(2200);
    expect(group.missingCostCount).toBe(0);
  });

  it('人均花费缺失的条目不参与合计，只计数', () => {
    const [group] = groupByYear([
      footprint({ id: 1, companions: 1, perCapitaCost: 900 }),
      footprint({ id: 2, perCapitaCost: null }),
      footprint({ id: 3 }),
    ]);

    expect(group.cost).toBe(1800);
    expect(group.missingCostCount).toBe(2);
  });

  it('花费合计四舍五入到分，不带浮点尾巴', () => {
    const [group] = groupByYear([
      footprint({ id: 1, companions: 0, perCapitaCost: 0.1 }),
      footprint({ id: 2, companions: 0, perCapitaCost: 0.2 }),
    ]);

    expect(group.cost).toBe(0.3);
  });

  it('停留天数只累加已填写值，缺失条数单独计数', () => {
    const [group] = groupByYear([
      footprint({ id: 1, stayDays: 3 }),
      footprint({ id: 2, stayDays: 2 }),
      footprint({ id: 3, stayDays: null }),
      footprint({ id: 4 }),
    ]);

    expect(group.stayDays).toBe(5);
    expect(group.missingStayDaysCount).toBe(2);
  });

  it('空数组返回空结果', () => {
    expect(groupByYear([])).toEqual([]);
  });
});
