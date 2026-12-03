// @vitest-environment happy-dom
import { afterEach, describe, expect, it } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import TransportCompareCard from './index';
import type { TransportCompareResult, TransportOption } from '../../types/transport';

afterEach(cleanup);

function trainOption(patch: Partial<TransportOption> = {}): TransportOption {
  return {
    type: 'train',
    name: 'G602',
    fromStation: '太原南',
    toStation: '北京西',
    departTime: '08:00',
    arriveTime: '11:12',
    durationMinutes: 192,
    estimatedCost: 476,
    costDescription: '二等座 ¥238 × 2 人（余票：有）',
    dataSource: 'mcp-train12306',
    available: true,
    queriedAt: '2026-12-02T21:00:00Z',
    ...patch,
  };
}

function drivingOption(patch: Partial<TransportOption> = {}): TransportOption {
  return {
    type: 'driving',
    name: '太原 → 北京 自驾',
    durationMinutes: 305,
    estimatedCost: 322.5,
    costDescription:
      '约 480 km；油费估算 ¥322.5（7.5L/100km × ¥8.0/L）；过路费不可用（高德未返回），合计不含过路费',
    distanceKm: 480,
    dataSource: 'amap',
    available: true,
    queriedAt: '2026-12-02T21:00:00Z',
    ...patch,
  };
}

function flightOption(patch: Partial<TransportOption> = {}): TransportOption {
  return {
    type: 'flight',
    name: 'MU5101',
    fromStation: '上海浦东',
    toStation: '北京首都',
    departTime: '07:25',
    arriveTime: '09:50',
    durationMinutes: 145,
    estimatedCost: null,
    costDescription: '航班动态不含票价，不可预订；状态：计划；准点率：100.00%；机型：A320',
    dataSource: 'mcp-variflight',
    available: true,
    queriedAt: '2026-12-02T21:00:00Z',
    ...patch,
  };
}

function compare(patch: Partial<TransportCompareResult> = {}): TransportCompareResult {
  return {
    departure: '太原',
    destination: '北京',
    travelDate: '2026-12-20',
    passengers: 2,
    options: [trainOption(), drivingOption()],
    train: { provider: 'train', status: 'available', hint: null },
    driving: { provider: 'driving', status: 'available', hint: null },
    queriedAt: '2026-12-02T21:00:00Z',
    ...patch,
  };
}

describe('TransportCompareCard', () => {
  it('渲染路线、日期、人数与两侧选项', () => {
    render(<TransportCompareCard compare={compare()} />);

    const card = screen.getByTestId('transport-compare-card');
    expect(card).toBeTruthy();
    expect(screen.getByText('交通对比')).toBeTruthy();
    // 路线是「太原 ⇄ 北京」一个文本块（含箭头图标），按整块文本断言
    expect(card.textContent).toContain('太原');
    expect(card.textContent).toContain('北京');
    expect(screen.getByText('12月20日 · 2 人')).toBeTruthy();

    expect(screen.getByText('G602')).toBeTruthy();
    expect(screen.getByText('太原南 → 北京西')).toBeTruthy();
    expect(screen.getByText('08:00 - 11:12')).toBeTruthy();
    expect(screen.getByText('3 小时 12 分')).toBeTruthy();
    expect(screen.getByText('¥476')).toBeTruthy();
    expect(screen.getByText('二等座 ¥238 × 2 人（余票：有）')).toBeTruthy();

    expect(screen.getByText('太原 → 北京 自驾')).toBeTruthy();
    expect(screen.getByText('5 小时 5 分')).toBeTruthy();
    expect(screen.getByText('¥322.5')).toBeTruthy();
    // 过路费缺失必须明说，不能只显示一个看起来包含过路费的总价
    expect(screen.getByText(/合计不含过路费/)).toBeTruthy();
  });

  it('数据来源与状态行来自后端字段：12306 标托管镜像，状态用后端词表', () => {
    render(<TransportCompareCard compare={compare()} />);

    expect(screen.getByText(/12306（第三方托管镜像）/)).toBeTruthy();
    expect(screen.getByText(/高德地图/)).toBeTruthy();
    expect(screen.getAllByText('已查询')).toHaveLength(2);
  });

  it('一侧没有选项时给出空结果提示，另一侧照常渲染', () => {
    render(
      <TransportCompareCard
        compare={compare({
          options: [drivingOption()],
          train: { provider: 'train', status: 'no_results', hint: '这条路线没有符合条件的车次' },
        })}
      />,
    );

    expect(screen.getByTestId('transport-train-empty').textContent).toContain('本次没有可用车次');
    expect(screen.queryByTestId('transport-driving-empty')).toBeNull();
    expect(screen.getByText('太原 → 北京 自驾')).toBeTruthy();
    // no_results 不是失败：状态行与提示都按「无结果」呈现
    expect(screen.getByText('无结果')).toBeTruthy();
    expect(screen.getByText('这条路线没有符合条件的车次')).toBeTruthy();
  });

  it('两侧都不可用时两个分区都提示空结果，状态原因照实展示', () => {
    render(
      <TransportCompareCard
        compare={compare({
          options: [],
          train: { provider: 'train', status: 'unavailable', hint: '12306 查询超时' },
          driving: { provider: 'driving', status: 'not_configured', hint: '未配置高德数据源' },
        })}
      />,
    );

    expect(screen.getByTestId('transport-train-empty')).toBeTruthy();
    expect(screen.getByTestId('transport-driving-empty')).toBeTruthy();
    expect(screen.getByText('不可用')).toBeTruthy();
    expect(screen.getByText('12306 查询超时')).toBeTruthy();
    expect(screen.getByText('未配置')).toBeTruthy();
    expect(screen.getByText('未配置高德数据源')).toBeTruthy();
  });

  it('费用缺失时写「未知」，不显示 ¥0 假装免费', () => {
    render(
      <TransportCompareCard
        compare={compare({
          options: [trainOption({ estimatedCost: null }), drivingOption({ estimatedCost: null })],
        })}
      />,
    );

    expect(screen.getByText('票价未知')).toBeTruthy();
    expect(screen.getByText('费用未知')).toBeTruthy();
    expect(screen.queryByText('¥0')).toBeNull();
  });

  it('明确边界：对比不购票、不锁定席位、不可预订，车次非全量', () => {
    render(<TransportCompareCard compare={compare()} />);

    const text = screen.getByTestId('transport-compare-card').textContent ?? '';
    expect(text).toContain('非全量比较');
    expect(text).toContain('不会购票');
    expect(text).toContain('预订航班');
    expect(text).toContain('不可预订');
    expect(text).toContain('非实时结算');
  });

  it('航班分区：显示航班号、机场、时刻与「无票价」，来源标飞常准', () => {
    render(
      <TransportCompareCard
        compare={compare({
          options: [trainOption(), flightOption(), drivingOption()],
          flight: { provider: 'flight', status: 'available', hint: null },
        })}
      />,
    );

    expect(screen.getByTestId('transport-group-flight')).toBeTruthy();
    expect(screen.getByText('MU5101')).toBeTruthy();
    expect(screen.getByText('上海浦东 → 北京首都')).toBeTruthy();
    expect(screen.getByText('07:25 - 09:50')).toBeTruthy();
    // 航班只有动态没有票价：显示「无票价」，绝不能是 ¥0
    expect(screen.getByText('无票价')).toBeTruthy();
    expect(screen.queryByText('¥0')).toBeNull();
    expect(screen.getByText(/飞常准（航班动态）/)).toBeTruthy();
    expect(screen.getByRole('heading', { name: '航班' })).toBeTruthy();
  });

  it('旧载荷没有 flight 状态：不渲染航班分区', () => {
    render(<TransportCompareCard compare={compare()} />);
    expect(screen.queryByTestId('transport-group-flight')).toBeNull();
  });

  it('航班本次未查询（短途门控）：分区保留并给出原因', () => {
    render(
      <TransportCompareCard
        compare={compare({
          flight: {
            provider: 'flight',
            status: 'not_called',
            hint: '两城直线距离约 400 km 且火车有结果，本次不查询航班',
          },
        })}
      />,
    );

    expect(screen.getByTestId('transport-flight-empty').textContent).toContain('本次没有可用航班');
    expect(screen.getByText(/本次不查询航班/)).toBeTruthy();
  });

  it('人数缺失时不展示人数口径（选项自带的票价口径行仍保留）', () => {
    const { container } = render(
      <TransportCompareCard compare={compare({ passengers: undefined })} />,
    );

    expect(screen.getByText('12月20日')).toBeTruthy();
    // 顶部 meta 行只剩日期；不能拿默认人数补一个假口径
    expect(container.querySelector('.tc-meta')?.textContent).toBe('12月20日');
  });

  it('未知 provider 状态不猜测，显示「状态未知」', () => {
    render(
      <TransportCompareCard
        compare={compare({
          train: { provider: 'train', status: 'vendor_throttled', hint: null },
        })}
      />,
    );
    expect(screen.getByText('状态未知')).toBeTruthy();
  });
});
