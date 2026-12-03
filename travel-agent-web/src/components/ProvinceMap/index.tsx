import { useEffect, useMemo, useRef, useState } from 'react';
import { Button, Spin } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { chartPalette } from '../../lib/chartTheme';
import type { EChartsType } from '../../lib/echarts';
import { useThemeStore } from '../../store/themeStore';
import type { FootprintProvinceStat } from '../../types/footprint';
import './provinceMap.css';

const MAP_NAME = 'china-provinces';
const GEO_URL = '/geo/china-provinces.json';

/** 地图注册从静态资源异步拉取（不 import GeoJSON，绕开包体门禁）；模块级缓存只注册一次 */
type MapChartModule = typeof import('../../lib/mapChart');
let mapReady: Promise<MapChartModule> | null = null;

async function ensureMapRegistered(): Promise<MapChartModule> {
  if (!mapReady) {
    mapReady = (async () => {
      const [mapModule, response] = await Promise.all([
        import('../../lib/mapChart'),
        fetch(GEO_URL),
      ]);
      if (!response.ok) {
        throw new Error('地图数据加载失败');
      }
      mapModule.registerMap(MAP_NAME, await response.json());
      return mapModule;
    })().catch((error: unknown) => {
      // 失败不缓存：下次挂载/重试可以重新拉取
      mapReady = null;
      throw error;
    });
  }
  return mapReady;
}

interface Props {
  byProvince: FootprintProvinceStat[];
  onSelectProvince?: (province: string) => void;
  /** 还没有省份的足迹条数：地图无数据时用它区分「没有足迹」与「足迹缺省份」 */
  missingProvinceCount?: number;
  onFillProvince?: () => void;
}

/**
 * 足迹地图（M4）：echarts 省份分档，复用 M3 stats 的 byProvince，不碰 MapLibre 的 FootprintMap。
 *
 * <p>分档按省份的「城市数」：1 城 / 2–3 城 / 4–9 城 / ≥10 城；只给有足迹的省份上色，
 * 点击有足迹的省份跳记录页并带 province 筛选；无足迹省份保持灰色、不可点（点了只会得到空列表）。
 * byProvince 为空但 missingProvinceCount &gt; 0 时如实说明是省份未补录，并给补录入口。
 */
export default function ProvinceMap({
  byProvince,
  onSelectProvince,
  missingProvinceCount = 0,
  onFillProvince,
}: Props) {
  const containerRef = useRef<HTMLDivElement>(null);
  const chartRef = useRef<EChartsType | null>(null);
  const themeMode = useThemeStore((s) => s.mode);
  const palette = useMemo(() => chartPalette(themeMode), [themeMode]);
  const [ready, setReady] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [retryKey, setRetryKey] = useState(0);

  useEffect(() => {
    let cancelled = false;
    ensureMapRegistered()
      .then((mapModule) => {
        if (cancelled || !containerRef.current) return;
        const chart = mapModule.echarts.init(containerRef.current);
        chartRef.current = chart;
        setReady(true);
        setLoading(false);
      })
      .catch((loadError: unknown) => {
        if (cancelled) return;
        setError(loadError instanceof Error ? loadError.message : '地图加载失败');
        setLoading(false);
      });
    return () => {
      cancelled = true;
      chartRef.current?.dispose();
      chartRef.current = null;
    };
  }, [retryKey]);

  const retry = () => {
    setLoading(true);
    setError(null);
    setRetryKey((key) => key + 1);
  };

  useEffect(() => {
    const chart = chartRef.current;
    if (!chart || !ready) return;
    const data = byProvince.map((item) => ({
      name: item.province,
      value: item.cityCount,
      footprintCount: item.footprintCount,
    }));
    chart.setOption(
      {
        animation: false,
        backgroundColor: 'transparent',
        tooltip: {
          trigger: 'item',
          backgroundColor: palette.tooltipBg,
          borderColor: palette.tooltipBorder,
          textStyle: { color: palette.tooltipText },
          formatter: (params: {
            name?: string;
            value?: number;
            data?: { footprintCount?: number };
          }) => {
            const count = params.data?.footprintCount;
            if (count == null) return `${params.name ?? ''}<br/>暂无足迹`;
            return `${params.name ?? ''}<br/>足迹 ${count} 条 · 城市 ${params.value ?? 0} 座`;
          },
        },
        visualMap: {
          type: 'piecewise',
          orient: 'horizontal',
          left: 'center',
          bottom: 0,
          itemWidth: 12,
          itemHeight: 10,
          itemGap: 12,
          textStyle: { color: palette.axisLabel },
          pieces: [
            { min: 10, label: '≥10 城', color: '#1d4ed8' },
            { min: 4, max: 9, label: '4–9 城', color: '#3b82f6' },
            { min: 2, max: 3, label: '2–3 城', color: '#93c5fd' },
            { min: 1, max: 1, label: '1 城', color: '#dbeafe' },
          ],
        },
        series: [
          {
            name: '足迹省份',
            type: 'map',
            map: MAP_NAME,
            roam: false,
            selectedMode: false,
            layoutCenter: ['50%', '44%'],
            layoutSize: '108%',
            label: { show: false },
            itemStyle: {
              areaColor: palette.mapNoData,
              borderColor: palette.mapBorder,
              borderWidth: 0.8,
            },
            emphasis: {
              label: { show: true, color: '#fff', fontSize: 12 },
              itemStyle: { areaColor: palette.mapEmphasis },
            },
            data,
          },
        ],
      },
      true,
    );

    const onClick = (params: unknown): void => {
      if (!params || typeof params !== 'object') return;
      const event = params as { componentType?: string; name?: string; value?: unknown };
      if (event.componentType !== 'series' || !event.name) return;
      // 无足迹省份没有 value（或为 0），点击只会得到空列表，因此不跳转
      if (typeof event.value !== 'number' || event.value <= 0) return;
      onSelectProvince?.(event.name);
    };
    chart.on('click', onClick);
    return () => {
      chart.off('click', onClick);
    };
  }, [byProvince, palette, ready, onSelectProvince]);

  return (
    <section className="province-map-card" data-testid="province-map">
      <div className="province-map-head">
        <h3>足迹地图</h3>
        <span>按省份城市数分档，点击有足迹的省份查看记录</span>
      </div>
      <div className="province-map-body">
        <div ref={containerRef} className="province-map-canvas" data-testid="province-map-canvas" />
        {loading && (
          <div className="province-map-overlay">
            <Spin />
          </div>
        )}
        {!loading && error && (
          <div className="province-map-overlay">
            <div className="province-map-error" role="alert">
              <span>{error}</span>
              <Button size="small" icon={<ReloadOutlined />} onClick={retry}>
                重试
              </Button>
            </div>
          </div>
        )}
        {!loading && !error && byProvince.length === 0 && (
          <div className="province-map-overlay province-map-empty">
            {missingProvinceCount > 0 ? (
              <>
                <span>{missingProvinceCount} 条足迹还没有省份，补录后地图会按省份着色</span>
                {onFillProvince ? (
                  <Button
                    size="small"
                    className="province-map-fill"
                    data-testid="province-map-fill"
                    onClick={onFillProvince}
                  >
                    去补录
                  </Button>
                ) : null}
              </>
            ) : (
              <span>还没有足迹，地图先留白</span>
            )}
          </div>
        )}
      </div>
    </section>
  );
}
