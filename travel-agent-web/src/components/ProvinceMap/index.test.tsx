// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import ProvinceMap from './index';

const chart = vi.hoisted(() => ({
  setOption: vi.fn(),
  on: vi.fn(),
  off: vi.fn(),
  dispose: vi.fn(),
  resize: vi.fn(),
}));
const registerMap = vi.hoisted(() => vi.fn());

vi.mock('../../lib/mapChart', () => ({
  echarts: { init: () => chart },
  registerMap,
}));

const GEO = {
  type: 'FeatureCollection',
  features: [{ type: 'Feature', properties: { name: '浙江省' }, geometry: null }],
};

function okFetch(): typeof fetch {
  return (async () => ({ ok: true, json: async () => GEO })) as unknown as typeof fetch;
}

beforeEach(() => {
  chart.setOption.mockReset();
  chart.on.mockReset();
  chart.off.mockReset();
  chart.dispose.mockReset();
  registerMap.mockReset();
  vi.stubGlobal('fetch', vi.fn(okFetch()));
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('ProvinceMap · 足迹地图（M4）', () => {
  it('异步注册本地 GeoJSON、按城市数分四档，并只让有足迹的省份可点', async () => {
    const onSelectProvince = vi.fn();
    render(
      <ProvinceMap
        byProvince={[
          { province: '浙江省', footprintCount: 5, cityCount: 3 },
          { province: '四川省', footprintCount: 2, cityCount: 1 },
        ]}
        onSelectProvince={onSelectProvince}
      />,
    );

    await waitFor(() => expect(registerMap).toHaveBeenCalledTimes(1));
    expect(registerMap).toHaveBeenCalledWith('china-provinces', GEO);
    await waitFor(() => expect(chart.setOption).toHaveBeenCalled());

    const option = chart.setOption.mock.calls[0][0];
    expect(option.visualMap.pieces).toHaveLength(4);
    expect(option.visualMap.pieces.map((piece: { label: string }) => piece.label)).toEqual([
      '≥10 城',
      '4–9 城',
      '2–3 城',
      '1 城',
    ]);
    expect(option.series[0].map).toBe('china-provinces');
    expect(option.series[0].data).toEqual([
      { name: '浙江省', value: 3, footprintCount: 5 },
      { name: '四川省', value: 1, footprintCount: 2 },
    ]);

    // 点击有足迹的省份 → 交给页面跳记录页；无足迹省份（value 0 / 缺失）不跳
    const clickHandler = chart.on.mock.calls.find((call) => call[0] === 'click')?.[1] as (
      params: Record<string, unknown>,
    ) => void;
    clickHandler({ componentType: 'series', name: '浙江省', value: 3 });
    expect(onSelectProvince).toHaveBeenCalledWith('浙江省');

    clickHandler({ componentType: 'series', name: '青海省', value: 0 });
    clickHandler({ componentType: 'series', name: '青海省' });
    expect(onSelectProvince).toHaveBeenCalledTimes(1);
  });

  it('没有任何省份数据时显示留白提示', async () => {
    render(<ProvinceMap byProvince={[]} />);

    expect(await screen.findByText('还没有足迹，地图先留白')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('省份未补录时说明缺口并给补录入口，不再说成「没有足迹」', async () => {
    const onFillProvince = vi.fn();
    render(
      <ProvinceMap byProvince={[]} missingProvinceCount={15} onFillProvince={onFillProvince} />,
    );

    expect(await screen.findByText('15 条足迹还没有省份，补录后地图会按省份着色')).toBeTruthy();
    expect(screen.queryByText('还没有足迹，地图先留白')).toBeNull();

    fireEvent.click(screen.getByTestId('province-map-fill'));
    expect(onFillProvince).toHaveBeenCalledTimes(1);
  });
});
