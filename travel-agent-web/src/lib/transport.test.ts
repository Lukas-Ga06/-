import { describe, expect, it } from 'vitest';
import {
  dataSourceLabel,
  formatClock,
  formatDuration,
  formatMoney,
  formatTravelDate,
  parseTransportCompareResult,
  providerLabel,
  providerStateView,
  providersOf,
  transportSummaryText,
} from './transport';
import type { TransportCompareResult } from '../types/transport';

/** 后端 `TransportCompareResult` 的真实形状（字段见 openapi.json 同名 schema） */
function payload(patch: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    departure: '太原',
    destination: '北京',
    travelDate: '2026-12-20',
    passengers: 2,
    options: [
      {
        type: 'train',
        name: 'G602',
        fromStation: '太原南',
        toStation: '北京西',
        departTime: '08:00',
        arriveTime: '11:12',
        durationMinutes: 192,
        estimatedCost: 476,
        costDescription: '二等座 ¥238 × 2 人（余票：有）',
        distanceKm: null,
        dataSource: 'mcp-train12306',
        available: true,
        unavailableReason: null,
        queriedAt: '2026-12-02T21:00:00Z',
      },
      {
        type: 'driving',
        name: '太原 → 北京 自驾',
        fromStation: null,
        toStation: null,
        departTime: null,
        arriveTime: null,
        durationMinutes: 305,
        estimatedCost: 322.5,
        costDescription:
          '约 480 km；油费估算 ¥322.5（7.5L/100km × ¥8.0/L）；过路费不可用（高德未返回），合计不含过路费',
        distanceKm: 480,
        dataSource: 'amap',
        available: true,
        unavailableReason: null,
        queriedAt: '2026-12-02T21:00:00Z',
      },
    ],
    train: { provider: 'train', status: 'available', hint: null },
    driving: { provider: 'driving', status: 'available', hint: null },
    queriedAt: '2026-12-02T21:00:00Z',
    ...patch,
  };
}

function parsed(patch: Record<string, unknown> = {}): TransportCompareResult {
  const compare = parseTransportCompareResult(payload(patch));
  if (!compare) throw new Error('fixture 应能解析出交通对比');
  return compare;
}

describe('parseTransportCompareResult', () => {
  it('解析核心字段、选项与两侧 provider 状态', () => {
    const compare = parsed();
    expect(compare.departure).toBe('太原');
    expect(compare.destination).toBe('北京');
    expect(compare.travelDate).toBe('2026-12-20');
    expect(compare.passengers).toBe(2);
    expect(compare.options).toHaveLength(2);
    expect(compare.options[0]).toMatchObject({
      type: 'train',
      name: 'G602',
      fromStation: '太原南',
      estimatedCost: 476,
      available: true,
    });
    expect(compare.train?.status).toBe('available');
    expect(compare.driving?.status).toBe('available');
    expect(compare.queriedAt).toBe('2026-12-02T21:00:00Z');
  });

  it('核心三元组缺失时整块丢弃，不渲染半截卡片', () => {
    expect(parseTransportCompareResult(payload({ departure: '' }))).toBeNull();
    expect(parseTransportCompareResult(payload({ destination: null }))).toBeNull();
    expect(parseTransportCompareResult(payload({ travelDate: '' }))).toBeNull();
    expect(parseTransportCompareResult(null)).toBeNull();
    expect(parseTransportCompareResult('transport')).toBeNull();
  });

  it('未知交通方式与结构不完整的单条选项被丢弃，其余选项保留', () => {
    const compare = parsed({
      options: [
        { type: 'ferry', name: '轮渡', dataSource: 'x', available: true },
        { type: 'flight', name: 'MU1234', dataSource: 'x', available: true },
        { type: 'train', name: '', dataSource: 'mcp-train12306', available: true },
        { type: 'train', name: 'G604', dataSource: 'mcp-train12306', available: false },
      ],
    });
    expect(compare.options).toHaveLength(2);
    expect(compare.options[0]).toMatchObject({ type: 'flight', name: 'MU1234' });
    expect(compare.options[1]).toMatchObject({ name: 'G604', available: false });
  });

  it('options 缺失或非数组时按空数组处理（两侧状态仍可展示）', () => {
    expect(parsed({ options: undefined }).options).toEqual([]);
    expect(parsed({ options: 'oops' }).options).toEqual([]);
  });

  it('非法 passengers 不补默认人数：缺失即不展示人数口径', () => {
    expect(parsed({ passengers: 0 }).passengers).toBeUndefined();
    expect(parsed({ passengers: 1.5 }).passengers).toBeUndefined();
    expect(parsed({ passengers: '2' }).passengers).toBeUndefined();
  });

  it('provider 行结构不完整时该侧为 null（不伪造状态）', () => {
    expect(parsed({ train: { provider: 'train' }, driving: undefined }).train).toBeNull();
    expect(parsed({ driving: undefined }).driving).toBeNull();
    expect(parsed({ flight: { status: 'available' } }).flight).toBeNull();
  });

  it('航班侧状态：真实字段被解析，旧后端缺失时是 null（不渲染航班分区）', () => {
    expect(parsed().flight ?? null).toBeNull();
    const withFlight = parsed({
      flight: { provider: 'flight', status: 'no_results', hint: '该日期没有直飞航班' },
    });
    expect(withFlight.flight).toMatchObject({ provider: 'flight', status: 'no_results' });
  });
});

describe('展示口径', () => {
  it('状态词表：只有 available 才是「已查询」，无结果不是失败', () => {
    expect(providerStateView('available')).toMatchObject({ label: '已查询', tone: 'ok' });
    expect(providerStateView('no_results')).toMatchObject({ label: '无结果', tone: 'info' });
    expect(providerStateView('unavailable')).toMatchObject({ label: '不可用', tone: 'warn' });
    expect(providerStateView('not_configured')).toMatchObject({ label: '未配置', tone: 'muted' });
    expect(providerStateView('not_called')).toMatchObject({ label: '本次未调用', tone: 'muted' });
    expect(providerStateView('error')).toMatchObject({ label: '出错', tone: 'danger' });
  });

  it('未知状态既不猜成功也不猜失败', () => {
    expect(providerStateView('throttled_by_vendor')).toEqual({
      label: '状态未知',
      tone: 'muted',
      hint: '后端未上报可识别的状态',
    });
    expect(providerStateView(null).label).toBe('状态未知');
  });

  it('provider 与数据来源使用用户可读名称，未知值原样保留', () => {
    expect(providerLabel('train')).toBe('火车');
    expect(providerLabel('driving')).toBe('自驾');
    expect(providerLabel('flight')).toBe('航班');
    expect(providerLabel('ferry')).toBe('ferry');
    expect(dataSourceLabel('mcp-train12306')).toBe('12306（第三方托管镜像）');
    expect(dataSourceLabel('amap')).toBe('高德地图');
    expect(dataSourceLabel('mcp-variflight')).toBe('飞常准（航班动态）');
    expect(dataSourceLabel('ctrip')).toBe('ctrip');
  });

  it('providersOf 只保留后端真的上报了的状态行，顺序为火车 → 航班 → 自驾', () => {
    const compare = parsed({
      flight: { provider: 'flight', status: 'not_called' },
      driving: undefined,
    });
    expect(providersOf(compare).map((provider) => provider.provider)).toEqual(['train', 'flight']);
  });

  it('时长：分档到分钟 / 小时 / 小时+分钟，非法值不显示', () => {
    expect(formatDuration(45)).toBe('45 分钟');
    expect(formatDuration(60)).toBe('1 小时');
    expect(formatDuration(192)).toBe('3 小时 12 分');
    expect(formatDuration(0)).toBe('');
    expect(formatDuration(-5)).toBe('');
    expect(formatDuration(null)).toBe('');
    expect(formatDuration(Number.NaN)).toBe('');
  });

  it('金额：整数不带小数，估算值保留一位', () => {
    expect(formatMoney(238)).toBe('238');
    expect(formatMoney(322.5)).toBe('322.5');
    expect(formatMoney(322.54)).toBe('322.5');
    expect(formatMoney(322.55)).toBe('322.6');
    expect(formatMoney(null)).toBe('');
    expect(formatMoney(Number.POSITIVE_INFINITY)).toBe('');
  });

  it('出行日期转中文月日；无法识别的格式原样返回', () => {
    expect(formatTravelDate('2026-12-20')).toBe('12月20日');
    expect(formatTravelDate('2026-01-05')).toBe('1月5日');
    expect(formatTravelDate('2026/12/20')).toBe('2026/12/20');
    expect(formatTravelDate('')).toBe('');
    expect(formatTravelDate(null)).toBe('');
  });

  it('查询时间按本地时区显示，非法值或缺失返回空串（不拿当前时间顶替）', () => {
    // 用本地时间构造 ISO，断言与时区无关
    const local = new Date(2026, 11, 20, 9, 5);
    expect(formatClock(local.toISOString())).toBe('12-20 09:05');
    expect(formatClock('not-a-date')).toBe('');
    expect(formatClock(null)).toBe('');
    expect(formatClock(undefined)).toBe('');
  });
});

describe('transportSummaryText（确认弹窗折叠头）', () => {
  it('概括趟数、最低火车总价与自驾历时/费用', () => {
    const text = transportSummaryText(parsed());
    expect(text).toContain('太原 → 北京');
    expect(text).toContain('12月20日');
    expect(text).toContain('火车 1 趟（¥476 起）');
    expect(text).toContain('自驾 5 小时 5 分 ¥322.5');
  });

  it('一侧没有选项时明确说「无可用车次 / 不可用」，不写 0 元', () => {
    const noTrain = transportSummaryText(
      parsed({
        options: [
          {
            type: 'train',
            name: 'G610',
            estimatedCost: 544,
            dataSource: 'mcp-train12306',
            available: true,
          },
        ],
        train: { provider: 'train', status: 'no_results' },
        driving: { provider: 'driving', status: 'unavailable', hint: '高德限流' },
      }),
    );
    expect(noTrain).toContain('火车 1 趟（¥544 起）');
    expect(noTrain).toContain('自驾本次不可用');

    const empty = transportSummaryText(parsed({ options: [], driving: undefined }));
    expect(empty).toContain('火车本次无可用车次');
    expect(empty).toContain('自驾本次不可用');
    expect(empty).not.toContain('¥0');
  });

  it('费用缺失时只写趟数/历时，不编金额', () => {
    const text = transportSummaryText(
      parsed({
        options: [
          { type: 'train', name: 'G602', dataSource: 'mcp-train12306', available: true },
          {
            type: 'driving',
            name: '自驾',
            durationMinutes: 120,
            dataSource: 'amap',
            available: true,
          },
        ],
      }),
    );
    expect(text).toContain('火车 1 趟');
    expect(text).not.toContain('起）');
    expect(text).toContain('自驾 2 小时');
    expect(text).not.toContain('¥');
  });

  it('有航班侧状态时摘要带上航班段；航班不含票价，不出现 ¥0', () => {
    const text = transportSummaryText(
      parsed({
        options: [
          { type: 'flight', name: 'MU5101', dataSource: 'mcp-variflight', available: true },
          {
            type: 'driving',
            name: '自驾',
            durationMinutes: 120,
            dataSource: 'amap',
            available: true,
          },
        ],
        train: { provider: 'train', status: 'no_results' },
        flight: { provider: 'flight', status: 'available' },
      }),
    );
    expect(text).toContain('火车本次无可用车次');
    expect(text).toContain('航班 1 班');
    expect(text).not.toContain('¥0');
  });

  it('航班未调用/无直飞/未配置各有明确文案；旧载荷不出现航班段', () => {
    expect(
      transportSummaryText(parsed({ flight: { provider: 'flight', status: 'not_called' } })),
    ).toContain('航班本次未查询');
    expect(
      transportSummaryText(parsed({ flight: { provider: 'flight', status: 'no_results' } })),
    ).toContain('航班本次无直飞');
    expect(
      transportSummaryText(parsed({ flight: { provider: 'flight', status: 'not_configured' } })),
    ).toContain('航班未配置');
    expect(
      transportSummaryText(parsed({ flight: { provider: 'flight', status: 'unavailable' } })),
    ).toContain('航班本次不可用');
    expect(transportSummaryText(parsed())).not.toContain('航班');
  });
});
