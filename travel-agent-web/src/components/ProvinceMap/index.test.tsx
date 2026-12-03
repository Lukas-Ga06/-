// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';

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

// 预热组件模块的首次转换（antd / icons 等依赖加载可能超过默认 5s 用例预算）
await import('./index');

interface ProvinceStat {
  province: string;
  footprintCount: number;
  cityCount: number;
}
interface ProvinceMapProps {
  byProvince: ProvinceStat[];
  onSelectProvince?: (province: string) => void;
  missingProvinceCount?: number;
  onFillProvince?: () => void;
}

const GEO = {
  type: 'FeatureCollection',
  features: [{ type: 'Feature', properties: { name: '浙江省' }, geometry: null }],
};

/** 真实省要素 + 九段线（name 为空、adcode 形如 100000_JD） */
const GEO_WITH_BOUNDARY = {
  type: 'FeatureCollection',
  features: [
    { type: 'Feature', properties: { name: '浙江省', adcode: '330000' }, geometry: null },
    { type: 'Feature', properties: { name: '', adcode: '100000_JD' }, geometry: null },
  ],
};

function okFetch(geo: unknown = GEO): typeof fetch {
  return (async () => ({
    ok: true,
    status: 200,
    json: async () => geo,
  })) as unknown as typeof fetch;
}

/**
 * 组件里的 mapReady 是模块级缓存：静态 import 会让「失败」用例被前一个成功用例短路，
 * 因此每个用例 resetModules 后动态 import，拿到独立的模块实例；vi.mock 的 hoisted mock 仍生效。
 */
async function mount(props: ProvinceMapProps) {
  vi.resetModules();
  const { default: ProvinceMap } = await import('./index');
  return render(<ProvinceMap {...props} />);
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
    await mount({
      byProvince: [
        { province: '浙江省', footprintCount: 5, cityCount: 3 },
        { province: '四川省', footprintCount: 2, cityCount: 1 },
      ],
      onSelectProvince,
    });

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
    await mount({ byProvince: [] });

    expect(await screen.findByText('还没有足迹，地图先留白')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('省份未补录时说明缺口并给补录入口，不再说成「没有足迹」', async () => {
    const onFillProvince = vi.fn();
    await mount({ byProvince: [], missingProvinceCount: 15, onFillProvince });

    expect(await screen.findByText('15 条足迹还没有省份，补录后地图会按省份着色')).toBeTruthy();
    expect(screen.queryByText('还没有足迹，地图先留白')).toBeNull();

    fireEvent.click(screen.getByTestId('province-map-fill'));
    expect(onFillProvince).toHaveBeenCalledTimes(1);
  });

  it('GeoJSON 加载失败时给出错误与重试；重试成功后完成注册并出图', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({ ok: false, status: 500 })) as unknown as typeof fetch,
    );
    await mount({ byProvince: [{ province: '浙江省', footprintCount: 5, cityCount: 3 }] });

    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('地图数据加载失败');
    expect(registerMap).not.toHaveBeenCalled();
    expect(chart.setOption).not.toHaveBeenCalled();

    // 失败不缓存：点重试后重新拉取，成功则正常注册并画图
    vi.stubGlobal('fetch', vi.fn(okFetch()) as unknown as typeof fetch);
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    await waitFor(() => expect(registerMap).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(chart.setOption).toHaveBeenCalled());
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('九段线要素被保留但不算省份：不进入 series data，点击空名要素不触发跳转', async () => {
    vi.stubGlobal('fetch', vi.fn(okFetch(GEO_WITH_BOUNDARY)) as unknown as typeof fetch);
    const onSelectProvince = vi.fn();
    await mount({
      byProvince: [{ province: '浙江省', footprintCount: 5, cityCount: 3 }],
      onSelectProvince,
    });

    await waitFor(() => expect(registerMap).toHaveBeenCalledTimes(1));
    const registered = registerMap.mock.calls[0][1];
    expect(registered.features).toHaveLength(2);
    expect(registered.features).toContainEqual(
      expect.objectContaining({
        properties: expect.objectContaining({ name: '', adcode: '100000_JD' }),
      }),
    );

    await waitFor(() => expect(chart.setOption).toHaveBeenCalled());
    // 地图 series 只放 byProvince 的省份，空名九段线不参与分档
    expect(chart.setOption.mock.calls[0][0].series[0].data).toEqual([
      { name: '浙江省', value: 3, footprintCount: 5 },
    ]);

    const clickHandler = chart.on.mock.calls.find((call) => call[0] === 'click')?.[1] as (
      params: Record<string, unknown>,
    ) => void;
    clickHandler({ componentType: 'series', name: '', value: 1 });
    clickHandler({ componentType: 'series', name: '', value: undefined });
    expect(onSelectProvince).not.toHaveBeenCalled();
  });
});
