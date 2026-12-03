import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Alert, App, Button, Empty, Spin } from 'antd';
import { ArrowLeftOutlined, ReloadOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import AppShell from '../../components/AppShell';
import ProvinceMap from '../../components/ProvinceMap';
import { getFootprintStats } from '../../api/footprint';
import { chartPalette } from '../../lib/chartTheme';
import { echarts, type EChartsType } from '../../lib/echarts';
import { useThemeStore } from '../../store/themeStore';
import type { FootprintStatsData } from '../../types/footprint';
import './stats.css';

const TRANSPORT_LABELS: Record<string, string> = {
  flight: '飞机',
  train: '火车',
  drive: '自驾',
  bus: '大巴',
  ship: '轮船',
  walk: '步行',
  other: '其他',
  unset: '未填',
};

const PIE_COLORS = ['#1f6feb', '#16a34a', '#d97706', '#7c5cd6', '#d6457a', '#2f9fb8', '#8b93a1'];

function formatKm(value: number): string {
  return value.toLocaleString('zh-CN', { maximumFractionDigits: 1 });
}

function formatMoney(value: number): string {
  return value.toLocaleString('zh-CN', { maximumFractionDigits: 0 });
}

/** 四张图与指标卡都用统计接口的同一份快照，避免各图口径漂移 */
function StatsCharts({ data }: { data: FootprintStatsData }) {
  const themeMode = useThemeStore((s) => s.mode);
  const palette = useMemo(() => chartPalette(themeMode), [themeMode]);
  const provinceRef = useRef<HTMLDivElement>(null);
  const yearRef = useRef<HTMLDivElement>(null);
  const transportRef = useRef<HTMLDivElement>(null);
  const costRef = useRef<HTMLDivElement>(null);
  const charts = useRef<Record<string, EChartsType>>({});
  // 全员未填花费时年度花费没有数据可画：不渲染空折线，改为说明文案
  const costEmpty = data.totalCost === 0 && data.missingCostCount === data.footprintCount;

  useEffect(() => {
    const targets: [string, HTMLDivElement | null][] = [
      ['province', provinceRef.current],
      ['year', yearRef.current],
      ['transport', transportRef.current],
      ['cost', costRef.current],
    ];
    targets.forEach(([key, element]) => {
      if (element) charts.current[key] = echarts.init(element);
    });
    const onResize = () => Object.values(charts.current).forEach((chart) => chart.resize());
    window.addEventListener('resize', onResize);
    return () => {
      window.removeEventListener('resize', onResize);
      Object.values(charts.current).forEach((chart) => chart.dispose());
      charts.current = {};
    };
  }, []);

  useEffect(() => {
    const tooltip = {
      backgroundColor: palette.tooltipBg,
      borderColor: palette.tooltipBorder,
      textStyle: { color: palette.tooltipText },
    };
    const axisLabel = { color: palette.axisLabel };
    const axisLine = { lineStyle: { color: palette.axisLine } };
    const splitLine = { lineStyle: { color: palette.axisLine, type: 'dashed' as const } };

    const province = charts.current.province;
    if (province) {
      const top = [...data.byProvince].slice(0, 10).reverse();
      province.setOption({
        animation: false,
        backgroundColor: 'transparent',
        grid: { left: 8, right: 24, top: 8, bottom: 8, containLabel: true },
        tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' }, ...tooltip },
        xAxis: { type: 'value', minInterval: 1, axisLabel, axisLine, splitLine },
        yAxis: { type: 'category', data: top.map((item) => item.province), axisLabel, axisLine },
        series: [
          {
            name: '足迹',
            type: 'bar',
            data: top.map((item) => item.footprintCount),
            barMaxWidth: 18,
            itemStyle: { color: palette.bar, borderRadius: [0, 4, 4, 0] },
          },
        ],
      });
    }

    const year = charts.current.year;
    if (year) {
      const rows = [...data.byYear].sort((a, b) => a.year - b.year);
      year.setOption({
        animation: false,
        backgroundColor: 'transparent',
        grid: { left: 8, right: 16, top: 16, bottom: 8, containLabel: true },
        tooltip: { trigger: 'axis', ...tooltip },
        xAxis: {
          type: 'category',
          data: rows.map((item) => String(item.year)),
          axisLabel,
          axisLine,
        },
        yAxis: { type: 'value', minInterval: 1, axisLabel, axisLine, splitLine },
        series: [
          {
            name: '足迹',
            type: 'bar',
            data: rows.map((item) => item.footprintCount),
            barMaxWidth: 28,
            itemStyle: { color: palette.bar, borderRadius: [4, 4, 0, 0] },
          },
        ],
      });
    }

    const transport = charts.current.transport;
    if (transport) {
      transport.setOption({
        animation: false,
        backgroundColor: 'transparent',
        tooltip: { trigger: 'item', formatter: '{b}：{c} 条（{d}%）', ...tooltip },
        legend: { bottom: 0, textStyle: { color: palette.legend }, icon: 'circle' },
        series: [
          {
            name: '交通方式',
            type: 'pie',
            radius: ['38%', '64%'],
            center: ['50%', '44%'],
            itemStyle: { borderColor: palette.pieBorder, borderWidth: 2 },
            label: { color: palette.textDim },
            data: data.byTransport.map((item, index) => ({
              name: TRANSPORT_LABELS[item.transportMode] ?? item.transportMode,
              value: item.count,
              itemStyle: { color: PIE_COLORS[index % PIE_COLORS.length] },
            })),
          },
        ],
      });
    }

    const cost = charts.current.cost;
    if (cost) {
      const rows = [...data.byYear].sort((a, b) => a.year - b.year);
      cost.setOption({
        animation: false,
        backgroundColor: 'transparent',
        grid: { left: 8, right: 16, top: 16, bottom: 8, containLabel: true },
        tooltip: { trigger: 'axis', valueFormatter: (value: unknown) => `¥${value}`, ...tooltip },
        xAxis: {
          type: 'category',
          data: rows.map((item) => String(item.year)),
          axisLabel,
          axisLine,
        },
        yAxis: { type: 'value', axisLabel, axisLine, splitLine },
        series: [
          {
            name: '花费（估算）',
            type: 'line',
            smooth: true,
            data: rows.map((item) => item.cost),
            symbolSize: 6,
            lineStyle: { color: palette.line, width: 2 },
            itemStyle: { color: palette.line },
            areaStyle: { color: palette.line, opacity: 0.12 },
          },
        ],
      });
    }
  }, [data, palette]);

  return (
    <div className="stats-charts" data-testid="stats-charts">
      <section className="stats-chart-card">
        <h3>省份分布</h3>
        {data.byProvince.length > 0 ? (
          <div ref={provinceRef} className="stats-chart" data-testid="stats-chart-province" />
        ) : (
          <p className="stats-chart-empty" data-testid="stats-chart-province-empty">
            还没有省份数据，补录省份后这里会显示分布
          </p>
        )}
      </section>
      <section className="stats-chart-card">
        <h3>年度足迹</h3>
        <div ref={yearRef} className="stats-chart" data-testid="stats-chart-year" />
      </section>
      <section className="stats-chart-card">
        <h3>交通方式</h3>
        <div ref={transportRef} className="stats-chart" data-testid="stats-chart-transport" />
      </section>
      <section className="stats-chart-card">
        <h3>
          年度花费 <span className="stats-chart-note">估算</span>
        </h3>
        {costEmpty ? (
          <p className="stats-chart-empty" data-testid="stats-chart-cost-empty">
            还没有填写人均花费，年度花费暂无数据
          </p>
        ) : (
          <div ref={costRef} className="stats-chart" data-testid="stats-chart-cost" />
        )}
      </section>
    </div>
  );
}

/** 足迹统计（M3）：指标卡 + 四张图；里程/花费都是估算，口径写在页脚与 capability-boundaries */
export default function StatsPage() {
  const navigate = useNavigate();
  const { message } = App.useApp();
  const [data, setData] = useState<FootprintStatsData | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  /** 只做请求与结果落盘：setState 都在 Promise 回调里，effect 体内不出现同步 setState */
  const requestStats = useCallback(
    () =>
      getFootprintStats()
        .then((result) => {
          setData(result);
          setError(null);
        })
        .catch((loadError: any) => {
          const text = loadError?.message || '统计加载失败，请稍后重试';
          setError(text);
          message.error(text);
        })
        .finally(() => setLoading(false)),
    [message],
  );

  const load = async () => {
    setLoading(true);
    setError(null);
    await requestStats();
  };

  const openProvince = useCallback(
    (province: string) => {
      // 复用记录页的 province 筛选链路（E1/E3）；返回时筛选仍可分享
      navigate(`/footprint/records?province=${encodeURIComponent(province)}`);
    },
    [navigate],
  );

  useEffect(() => {
    void requestStats();
  }, [requestStats]);

  // 省份分布只累加已补录的省份：差额如实提示，不把缺数据当「去过 0 个省份」
  const missingProvinceCount = data
    ? Math.max(
        0,
        data.footprintCount - data.byProvince.reduce((sum, row) => sum + row.footprintCount, 0),
      )
    : 0;

  const openRecords = useCallback(() => navigate('/footprint/records'), [navigate]);

  return (
    <AppShell active="footprint">
      <div className="stats-page">
        <div className="stats-head">
          <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/footprint')}>
            返回足迹
          </Button>
          <div>
            <h1>足迹统计</h1>
            <p>去过的地方、花过的钱与走过的路，都按当前账号的真实足迹聚合。</p>
          </div>
          <Button icon={<ReloadOutlined />} onClick={() => void load()}>
            刷新
          </Button>
        </div>

        {loading ? (
          <div className="stats-loading" data-testid="stats-loading">
            <Spin />
          </div>
        ) : error ? (
          <Empty description={error}>
            <Button type="primary" onClick={() => void load()}>
              重试
            </Button>
          </Empty>
        ) : data && data.footprintCount > 0 ? (
          <>
            <div className="stats-cards" data-testid="stats-cards">
              <div className="stats-card">
                <div className="stats-card-value">{data.footprintCount}</div>
                <div className="stats-card-label">足迹（条）</div>
              </div>
              <div className="stats-card">
                <div className="stats-card-value">{data.cityCount}</div>
                <div className="stats-card-label">城市（座）</div>
              </div>
              <div className="stats-card">
                <div className="stats-card-value">{data.provinceCount}</div>
                <div className="stats-card-label">省份（个）</div>
              </div>
              <div className="stats-card">
                <div className="stats-card-value">{formatKm(data.totalMileageKm)}</div>
                <div className="stats-card-label">里程（km，估算）</div>
              </div>
            </div>

            {missingProvinceCount > 0 ? (
              <div className="stats-missing-province" data-testid="stats-missing-province">
                <Alert
                  type="warning"
                  showIcon
                  message={`有 ${missingProvinceCount} 条足迹还没有省份，省份分布与地图只统计已补录的省份。`}
                  action={
                    <Button size="small" onClick={openRecords}>
                      去补录
                    </Button>
                  }
                />
              </div>
            ) : null}

            <ProvinceMap
              byProvince={data.byProvince}
              onSelectProvince={openProvince}
              missingProvinceCount={missingProvinceCount}
              onFillProvince={openRecords}
            />

            <StatsCharts data={data} />

            <p className="stats-footnote" data-testid="stats-footnote">
              里程按到访顺序的相邻城市坐标直线距离估算
              {data.excludedCount > 0 ? `；${data.excludedCount} 条无坐标足迹未计入里程` : ''}。
              花费按「人均 ×（同行人数 + 1）」估算，合计 ¥{formatMoney(data.totalCost)}
              {data.missingCostCount > 0 ? `，${data.missingCostCount} 条未填人均花费` : ''}。
            </p>
          </>
        ) : (
          <Empty description="还没有足迹，先去记录一次旅行吧">
            <Button type="primary" onClick={() => navigate('/footprint')}>
              去记录
            </Button>
          </Empty>
        )}
      </div>
    </AppShell>
  );
}
