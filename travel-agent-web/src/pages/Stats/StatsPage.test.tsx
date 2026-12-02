// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App } from 'antd';
import { MemoryRouter, useLocation } from 'react-router-dom';
import StatsPage from './StatsPage';
import type { FootprintStatsData } from '../../types/footprint';

const api = vi.hoisted(() => ({ getFootprintStats: vi.fn() }));
vi.mock('../../api/footprint', () => ({ getFootprintStats: api.getFootprintStats }));
vi.mock('../../components/AppShell', () => ({
  default: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
}));

const chartMock = vi.hoisted(() => ({
  setOption: vi.fn(),
  resize: vi.fn(),
  dispose: vi.fn(),
  clear: vi.fn(),
}));
vi.mock('../../lib/echarts', () => ({
  echarts: { init: vi.fn(() => chartMock) },
}));

function statsFixture(overrides: Partial<FootprintStatsData> = {}): FootprintStatsData {
  return {
    footprintCount: 12,
    cityCount: 7,
    provinceCount: 4,
    excludedCount: 2,
    totalMileageKm: 3456.7,
    totalCost: 8900,
    missingCostCount: 3,
    byProvince: [
      { province: '浙江省', footprintCount: 5, cityCount: 3 },
      { province: '四川省', footprintCount: 3, cityCount: 2 },
    ],
    byYear: [
      { year: 2025, footprintCount: 7, cost: 5600, missingCostCount: 1 },
      { year: 2024, footprintCount: 5, cost: 3300, missingCostCount: 2 },
    ],
    byTransport: [
      { transportMode: 'train', count: 6 },
      { transportMode: 'flight', count: 4 },
      { transportMode: 'unset', count: 2 },
    ],
    ...overrides,
  };
}

/** 记录当前路由：统计页的「去补录」应跳到记录墙 */
function LocationProbe() {
  const location = useLocation();
  return <span data-testid="location-path">{location.pathname}</span>;
}

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/footprint/stats']}>
      <App>
        <StatsPage />
        <LocationProbe />
      </App>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  api.getFootprintStats.mockReset();
  chartMock.setOption.mockReset();
  chartMock.resize.mockReset();
  chartMock.dispose.mockReset();
});
afterEach(cleanup);

describe('StatsPage · 足迹统计（M3）', () => {
  it('渲染指标卡与四张图，并标注里程/花费口径与排除条数', async () => {
    api.getFootprintStats.mockResolvedValue(statsFixture());
    renderPage();

    expect(await screen.findByText('12')).toBeTruthy();
    expect(screen.getByText('7')).toBeTruthy();
    expect(screen.getByText('4')).toBeTruthy();
    expect(screen.getByText('3,456.7')).toBeTruthy();
    expect(screen.getByTestId('stats-charts')).toBeTruthy();

    await waitFor(() => expect(chartMock.setOption).toHaveBeenCalledTimes(4));
    expect(screen.getByTestId('stats-footnote').textContent).toContain('2 条无坐标足迹未计入里程');
    expect(screen.getByTestId('stats-footnote').textContent).toContain('合计 ¥8,900');
    expect(screen.getByTestId('stats-footnote').textContent).toContain('3 条未填人均花费');
  });

  it('有足迹但省份与花费都未补录时：如实提示缺口、不渲染空图，并可一键去补录', async () => {
    api.getFootprintStats.mockResolvedValue(
      statsFixture({
        footprintCount: 15,
        cityCount: 2,
        provinceCount: 0,
        excludedCount: 0,
        totalMileageKm: 0,
        totalCost: 0,
        missingCostCount: 15,
        byProvince: [],
        byYear: [{ year: 2026, footprintCount: 15, cost: 0, missingCostCount: 15 }],
        byTransport: [{ transportMode: 'unset', count: 15 }],
      }),
    );
    renderPage();

    const alert = await screen.findByTestId('stats-missing-province');
    expect(alert.textContent).toContain('有 15 条足迹还没有省份');
    expect(alert.textContent).toContain('省份分布与地图只统计已补录的省份');

    expect(screen.getByTestId('stats-chart-province-empty')).toBeTruthy();
    expect(screen.queryByTestId('stats-chart-province')).toBeNull();
    expect(screen.getByTestId('stats-chart-cost-empty')).toBeTruthy();
    expect(screen.queryByTestId('stats-chart-cost')).toBeNull();
    // 只有年度足迹、交通方式两张图有数据可画
    await waitFor(() => expect(chartMock.setOption).toHaveBeenCalledTimes(2));

    fireEvent.click(within(alert).getByRole('button', { name: '去补录' }));
    await waitFor(() =>
      expect(screen.getByTestId('location-path').textContent).toBe('/footprint/records'),
    );
  });

  it('没有足迹时显示空态，不渲染图表', async () => {
    api.getFootprintStats.mockResolvedValue(
      statsFixture({
        footprintCount: 0,
        cityCount: 0,
        provinceCount: 0,
        excludedCount: 0,
        totalMileageKm: 0,
        totalCost: 0,
        missingCostCount: 0,
        byProvince: [],
        byYear: [],
        byTransport: [],
      }),
    );
    renderPage();

    expect(await screen.findByText('还没有足迹，先去记录一次旅行吧')).toBeTruthy();
    expect(screen.queryByTestId('stats-charts')).toBeNull();
  });

  it('加载失败显示错误与重试；重试成功后恢复内容', async () => {
    api.getFootprintStats
      .mockRejectedValueOnce(new Error('统计服务暂时不可用'))
      .mockResolvedValueOnce(statsFixture());
    renderPage();

    expect((await screen.findAllByText('统计服务暂时不可用')).length).toBeGreaterThan(0);
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    await waitFor(() => expect(screen.getByText('12')).toBeTruthy());
    expect(api.getFootprintStats).toHaveBeenCalledTimes(2);
  });
});
