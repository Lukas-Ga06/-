// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App } from 'antd';
import { MemoryRouter } from 'react-router-dom';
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

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/footprint/stats']}>
      <App>
        <StatsPage />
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
