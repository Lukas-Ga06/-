import { describe, expect, it } from 'vitest';
import { formatSolarDate, parseAlmanacInfo } from './almanac';

const ALMANAC = {
  solarDate: '2026-12-03',
  lunarDate: '二〇二六年十月廿五',
  ganzhi: '丙午年 己亥月 辛亥日',
  suitable: ['祭祀', '出行'],
  unsuitable: ['开市', '动土'],
  travelAdvice: '宜出行',
  source: 'lunar-java（本地计算）',
  disclaimer: '黄历仅作传统文化参考，不构成交通、天气或安全判断依据。',
};

describe('parseAlmanacInfo · 边界解析', () => {
  it('完整载荷逐字段保留，宜/忌词条顺序不变', () => {
    expect(parseAlmanacInfo(ALMANAC)).toEqual(ALMANAC);
  });

  it('公历或农历日期缺失时整块丢弃', () => {
    expect(parseAlmanacInfo({ ...ALMANAC, solarDate: undefined })).toBeNull();
    expect(parseAlmanacInfo({ ...ALMANAC, lunarDate: '' })).toBeNull();
    expect(parseAlmanacInfo({ ...ALMANAC, lunarDate: 2026 })).toBeNull();
  });

  it('宜/忌不是数组时归为空列表，不抛异常', () => {
    const parsed = parseAlmanacInfo({
      ...ALMANAC,
      suitable: '出行',
      unsuitable: { 0: '开市' },
    });
    expect(parsed?.suitable).toEqual([]);
    expect(parsed?.unsuitable).toEqual([]);
  });

  it('词条里的空串与非字符串被剔除，其余原样保留', () => {
    const parsed = parseAlmanacInfo({
      ...ALMANAC,
      suitable: ['  ', '出行', 3, null, '祈福'],
    });
    expect(parsed?.suitable).toEqual(['出行', '祈福']);
  });

  it('非对象载荷一律返回 null（含 null / 数组 / 字符串）', () => {
    expect(parseAlmanacInfo(null)).toBeNull();
    expect(parseAlmanacInfo(undefined)).toBeNull();
    expect(parseAlmanacInfo([])).toBeNull();
    expect(parseAlmanacInfo('almanac')).toBeNull();
    expect(parseAlmanacInfo(42)).toBeNull();
  });

  it('可选字段缺失时为 null，不编造来源或免责声明', () => {
    const parsed = parseAlmanacInfo({ solarDate: '2026-12-03', lunarDate: '十月廿五' });
    expect(parsed).toEqual({
      solarDate: '2026-12-03',
      lunarDate: '十月廿五',
      ganzhi: null,
      suitable: [],
      unsuitable: [],
      travelAdvice: null,
      source: null,
      disclaimer: null,
    });
  });
});

describe('formatSolarDate', () => {
  it('ISO 日期格式化成「年月日」', () => {
    expect(formatSolarDate('2026-12-03')).toBe('2026年12月3日');
    expect(formatSolarDate('2026-01-09')).toBe('2026年1月9日');
  });

  it('无法识别的格式原样返回，不猜日期', () => {
    expect(formatSolarDate('2026/12/03')).toBe('2026/12/03');
    expect(formatSolarDate('')).toBe('');
  });
});
