import { useEffect, useState } from 'react';
import { App, Segmented, Spin, Tooltip } from 'antd';
import {
  AppstoreOutlined,
  ArrowLeftOutlined,
  BarChartOutlined,
  CameraOutlined,
  EnvironmentOutlined,
  ExclamationCircleFilled,
  GiftOutlined,
  GlobalOutlined,
  PlayCircleOutlined,
  ReloadOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import AppShell from '../../components/AppShell';
import CityDrawer from '../../components/CityDrawer';
import EmptyState from '../../components/EmptyState';
import FootprintMap from '../../components/FootprintMap';
import { useUIStore } from '../../store/uiStore';
import { useThemeStore } from '../../store/themeStore';
import { cityColor } from '../../lib/cityColor';
import {
  footprintStats,
  orderedFootprints,
  tripDays,
  tripRangeLabel,
  visitedPoints,
} from '../../components/FootprintMap/footprintData';
import { getExpenseOverview } from '../../api/expense';
import { listDiaries, listFootprints } from '../../api/footprint';
import { useAccessTicket } from '../../api/ticket';
import { getTripsMap } from '../../api/trip';
import type { ExpenseOverview } from '../../types/expense';
import type { Footprint, TravelDiary } from '../../types/footprint';
import type { TripMapPoint } from '../../types/trip';
import DiaryList from './DiaryList';
import FootprintRecords from './FootprintRecords';
import './footprint.css';

type ViewMode = 'trip' | 'city';
type AsideView = 'trip' | 'footprint' | 'diary';

const ASIDE_OPTIONS: { label: string; value: AsideView }[] = [
  { label: '行程', value: 'trip' },
  { label: '足迹', value: 'footprint' },
  { label: '日记', value: 'diary' },
];

const VIEW_OPTIONS: { value: ViewMode; label: string }[] = [
  { value: 'trip', label: '按行程' },
  { value: 'city', label: '按城市' },
];

const ASIDE_TITLES: Record<AsideView, string> = {
  trip: '时间线',
  footprint: '到访记录',
  diary: '旅行日记',
};

/** 城市名口径与 FootprintMap 的城市聚合、CityDrawer 的过滤保持一致 */
function cityOf(point: TripMapPoint): string {
  return (point.destination ?? point.name ?? '未命名').trim() || '未命名';
}

/** 时间线日期行：同年只写右端月日（2026.11.29 – 12.01）；解析不了时退回原有的范围文案 */
function rangeLabel(point: TripMapPoint): string {
  const pattern = /^(\d{4})-(\d{2})-(\d{2})/;
  const startRaw = point.startDate ?? '';
  const endRaw = point.endDate ?? startRaw;
  const start = pattern.exec(startRaw);
  const end = pattern.exec(endRaw);
  if (!start || !end) {
    return tripRangeLabel(point);
  }
  const left = `${start[1]}.${start[2]}.${start[3]}`;
  if (startRaw === endRaw) {
    return left;
  }
  const right = end[1] === start[1] ? `${end[2]}.${end[3]}` : `${end[1]}.${end[2]}.${end[3]}`;
  return `${left} – ${right}`;
}

/** 进行中的行程写「第 N 天」（按出发日期推算并夹在 1..总天数），其余写总天数 */
function dayLabel(point: TripMapPoint): string {
  const total = tripDays(point);
  if (point.phase !== 'ONGOING') {
    return `${total} 天`;
  }
  const start = Date.parse(point.startDate ?? '');
  if (Number.isNaN(start)) {
    return `${total} 天`;
  }
  const day = Math.floor((Date.now() - start) / 86400000) + 1;
  return `第 ${Math.min(Math.max(day, 1), total)} 天`;
}

/** 金额带千分位；没填预算时不写成 ¥0 */
function moneyLabel(value: number | null | undefined): string {
  return value == null ? '未设预算' : `¥${Math.round(value).toLocaleString('zh-CN')}`;
}

/** 我的足迹：3D 球体地图 + 时间线 + 按时间回放 */
export default function FootprintPage() {
  const navigate = useNavigate();
  const { message } = App.useApp();
  const [points, setPoints] = useState<TripMapPoint[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [focusTripId, setFocusTripId] = useState<number | null>(null);
  const [playSignal, setPlaySignal] = useState(0);
  const [touring, setTouring] = useState(false);
  const [viewMode, setViewMode] = useState<ViewMode>('trip');
  const [selectedCity, setSelectedCity] = useState<string | null>(null);
  const [overview, setOverview] = useState<ExpenseOverview | null>(null);
  const [asideView, setAsideView] = useState<AsideView>('trip');
  const [footprints, setFootprints] = useState<Footprint[]>([]);
  const [diaries, setDiaries] = useState<TravelDiary[]>([]);
  const [recordsLoading, setRecordsLoading] = useState(false);
  const ticket = useAccessTicket('media-read');
  const openAssistant = useUIStore((s) => s.openAssistant);
  const askAssistant = useUIStore((s) => s.askAssistant);
  // 地图自带深色底图：不传主题时深色页面里会嵌一张刺眼的白底图
  const themeMode = useThemeStore((s) => s.mode);

  /** 只做请求与结果落盘：挂载路径调用它，因此 effect 体内不会发生同步 setState */
  const fetchPoints = () =>
    getTripsMap()
      .then((rows) => {
        setPoints(rows);
        setError(null);
      })
      .catch((e: any) => setError(e?.message || '足迹加载失败'));

  /** 支出概览只服务城市抽屉里的「计划 vs 实际」：失败退回 0，不阻断足迹与照片主链路 */
  const fetchSpend = () =>
    getExpenseOverview()
      .then((data) => setOverview(data))
      .catch(() => {
        console.warn('[footprint] 支出概览加载失败，城市详情里的实际支出暂按 0 展示');
        setOverview(null);
      });

  /** 足迹记录与日记是独立数据源：失败不阻断地图主链路，只让对应列表为空 */
  const fetchRecords = () => {
    setRecordsLoading(true);
    return Promise.all([listFootprints({ limit: 50 }), listDiaries({ limit: 50 })])
      .then(([nextFootprints, nextDiaries]) => {
        setFootprints(nextFootprints.items);
        setDiaries(nextDiaries.items);
      })
      .catch(() => {
        console.warn('[footprint] 足迹记录/日记加载失败，暂不展示列表');
      })
      .finally(() => setRecordsLoading(false));
  };

  /** 用户点刷新/重试时重拉：先清掉上一次的错误并回到加载态 */
  const load = () => {
    setError(null);
    setPoints(null);
    void fetchPoints();
    void fetchSpend();
    void fetchRecords();
  };

  useEffect(() => {
    // points 初值已是 null、error 初值已是 null：挂载即拉数据不需要再同步 setState
    void fetchPoints();
    void fetchSpend();
    // eslint-disable-next-line react-hooks/set-state-in-effect -- 挂载即从服务端拉取足迹/日记，与上方两条取数同一写法
    void fetchRecords();
  }, []);

  // 足迹只认真实打卡：计划/未来行程不计入「去过」，也不上图
  const visited = visitedPoints(points ?? []);
  const stats = footprintStats(visited);
  // 列表按时间倒序（最近的旅行在最上面），回放顺序由地图按时间正序处理
  const recentFirst = orderedFootprints(visited).slice().reverse();
  const unlocatedCount = stats.trips - stats.located;
  const hasPlannedOnly = (points?.length ?? 0) > 0 && stats.trips === 0;

  const subtitle =
    stats.trips === 0
      ? hasPlannedOnly
        ? '已有行程计划，完成行程项后这里会留下真实足迹'
        : '每次旅行都会在这里留下一个光点'
      : `去过 ${stats.cities} 个城市 · ${stats.trips} 次旅行 · ${stats.days} 天`;

  /** tripId -> 实际记账金额，供 CityDrawer 展示「计划 vs 实际」 */
  const spendByTrip: Record<number, number> = {};
  (overview?.byTrip ?? []).forEach((t) => {
    if (t.tripId > 0) spendByTrip[t.tripId] = Number(t.total ?? 0);
  });

  const flyTo = (tripId: number) => {
    setFocusTripId(null);
    // 先清空再设置，保证连点同一条也能重新定位
    window.requestAnimationFrame(() => setFocusTripId(tripId));
  };

  const replay = () => {
    if (stats.located === 0) {
      message.warning(
        hasPlannedOnly
          ? '还没有实际打卡的足迹：完成行程项后这里才会亮起光点'
          : '还没有可定位的行程，先去规划一次旅行吧',
      );
      return;
    }
    setPlaySignal((v) => v + 1);
  };

  return (
    <AppShell active="footprint">
      <div className="fp-page">
        <header className="fp-head">
          <Tooltip title="回到首页">
            <button
              type="button"
              className="k-icon-btn"
              onClick={() => navigate('/')}
              aria-label="回到首页"
            >
              <ArrowLeftOutlined aria-hidden="true" />
            </button>
          </Tooltip>
          <div className="fp-title">
            <h1 className="k-page-title">旅行足迹</h1>
            <p className="fp-subtitle">{subtitle}</p>
          </div>
          <nav className="k-seg fp-nav" aria-label="足迹模块导航">
            <span className="k-seg-item is-active fp-nav-current" aria-current="page">
              <GlobalOutlined aria-hidden="true" /> 足迹
            </span>
            <button
              type="button"
              className="k-seg-item"
              onClick={() => navigate('/footprint/records')}
              data-testid="footprint-records-entry"
            >
              <AppstoreOutlined aria-hidden="true" /> 记录墙
            </button>
            <button
              type="button"
              className="k-seg-item"
              onClick={() => navigate('/footprint/wishlist')}
              data-testid="footprint-wishlist-entry"
            >
              <GiftOutlined aria-hidden="true" /> 心愿单
            </button>
            <button
              type="button"
              className="k-seg-item"
              onClick={() => navigate('/footprint/stats')}
              data-testid="footprint-stats-entry"
            >
              <BarChartOutlined aria-hidden="true" /> 统计
            </button>
          </nav>
        </header>

        <section className="k-card fp-stats" aria-label="足迹统计">
          <div className="fp-stat">
            <span className="k-stat-num">{stats.trips}</span>
            <span className="k-stat-label">行程</span>
          </div>
          <span className="k-divider-v" aria-hidden="true" />
          <div className="fp-stat">
            <span className="k-stat-num">{stats.cities}</span>
            <span className="k-stat-label">城市</span>
          </div>
          <span className="k-divider-v" aria-hidden="true" />
          <div className="fp-stat">
            <span className="k-stat-num">{stats.days}</span>
            <span className="k-stat-label">旅行天数</span>
          </div>
          <span className="k-divider-v" aria-hidden="true" />
          <div className="fp-stat">
            <span className="k-stat-num">{moneyLabel(stats.budget)}</span>
            <span className="k-stat-label">预算合计</span>
          </div>
          {unlocatedCount > 0 && (
            <span className="fp-stat-note">另有 {unlocatedCount} 次未定位</span>
          )}
        </section>

        <div className="fp-body">
          <aside className="k-card fp-aside" aria-label="行程时间线">
            <div className="fp-aside-head">
              <h2 className="k-title-2">{ASIDE_TITLES[asideView]}</h2>
              <span className="k-sub">由近及远</span>
            </div>
            <Segmented
              block
              size="small"
              className="fp-aside-switch"
              options={ASIDE_OPTIONS}
              value={asideView}
              onChange={(value) => setAsideView(value as AsideView)}
              data-testid="footprint-aside-switch"
            />
            {asideView === 'footprint' ? (
              <FootprintRecords
                footprints={footprints}
                loading={recordsLoading}
                ticket={ticket}
                onChanged={() => void fetchRecords()}
              />
            ) : asideView === 'diary' ? (
              <DiaryList
                diaries={diaries}
                loading={recordsLoading}
                ticket={ticket}
                onChanged={() => void fetchRecords()}
              />
            ) : (
              <>
                {points === null && !error ? (
                  <div className="fp-aside-loading">
                    <Spin />
                  </div>
                ) : error ? (
                  // 加载失败不是「没有足迹」：错误由地图区域统一展示与重试
                  <div className="fp-aside-empty">
                    <span className="fp-aside-note">时间线加载失败</span>
                  </div>
                ) : recentFirst.length === 0 ? (
                  <div className="fp-aside-empty">
                    <EmptyState
                      testId="footprint-empty"
                      icon={<GlobalOutlined aria-hidden="true" />}
                      title={hasPlannedOnly ? '还没有实际打卡的足迹' : '还没有足迹'}
                      hint={
                        hasPlannedOnly
                          ? '在行程页把安排标为「完成」，这里才会亮起光点。'
                          : '规划并走完一次旅行，足迹会按实际到访记录。'
                      }
                      action={{
                        label: hasPlannedOnly ? '去行程里打卡' : '去规划第一次旅行',
                        onClick: () => navigate('/travel'),
                      }}
                    />
                  </div>
                ) : (
                  <div className="fp-tl-list">
                    {recentFirst.map((point) => {
                      const city = cityOf(point);
                      return (
                        <div
                          key={point.tripId}
                          className="fp-tl"
                          onClick={() => flyTo(point.tripId)}
                        >
                          <span className="fp-tl-rail" aria-hidden="true">
                            <span
                              className="fp-tl-dot"
                              style={{ borderColor: cityColor(city, point.tripId) }}
                            />
                            <span className="fp-tl-line" />
                          </span>
                          <div className="fp-tl-body">
                            <div className="fp-tl-top">
                              <button
                                type="button"
                                className="fp-tl-city"
                                title="在地图上定位"
                                onClick={(e) => {
                                  e.stopPropagation();
                                  flyTo(point.tripId);
                                }}
                              >
                                {city}
                              </button>
                              {point.phase === 'ONGOING' && (
                                <span className="k-badge k-badge--green">进行中</span>
                              )}
                              <span
                                className={`fp-tl-budget${point.budget == null ? ' is-muted' : ''}`}
                              >
                                {moneyLabel(point.budget)}
                              </span>
                            </div>
                            <div className="fp-tl-meta">
                              {rangeLabel(point)} · {dayLabel(point)}
                            </div>
                            <div className="fp-tl-actions">
                              <button
                                type="button"
                                className="k-btn-outline fp-tl-photo"
                                onClick={(e) => {
                                  e.stopPropagation();
                                  setSelectedCity(city);
                                }}
                                aria-label={`查看${city}的照片`}
                              >
                                <CameraOutlined aria-hidden="true" /> 照片
                              </button>
                              <button
                                type="button"
                                className="fp-tl-enter"
                                onClick={(e) => {
                                  e.stopPropagation();
                                  navigate(`/trip/${point.tripId}`);
                                }}
                                title="进入行程"
                              >
                                <EnvironmentOutlined aria-hidden="true" /> 进入
                              </button>
                            </div>
                          </div>
                        </div>
                      );
                    })}
                  </div>
                )}
              </>
            )}
          </aside>

          <section className="k-card fp-main" aria-label="足迹地图">
            <div className="fp-main-head">
              <Segmented
                className="fp-view-switch"
                aria-label="足迹查看方式"
                value={viewMode}
                onChange={(value) => setViewMode(value as ViewMode)}
                options={VIEW_OPTIONS}
                data-testid="footprint-view-switch"
              />
              <div className="fp-map-actions">
                <button
                  type="button"
                  className="k-btn-outline"
                  onClick={load}
                  disabled={points === null && !error}
                >
                  <ReloadOutlined aria-hidden="true" /> 刷新
                </button>
                <button
                  type="button"
                  className="k-btn-dark"
                  onClick={replay}
                  disabled={touring || stats.located === 0}
                >
                  <PlayCircleOutlined aria-hidden="true" /> {touring ? '回放中…' : '回放足迹'}
                </button>
              </div>
            </div>
            <div className="fp-map-body">
              {error ? (
                <div className="fp-state" role="alert">
                  <ExclamationCircleFilled className="fp-state-icon" aria-hidden="true" />
                  <p className="fp-state-title">足迹加载失败</p>
                  <p className="fp-state-detail">{error}</p>
                  <button type="button" className="k-btn-outline" onClick={load}>
                    重试
                  </button>
                </div>
              ) : points === null ? (
                <div className="fp-state">
                  <Spin size="large" />
                  <span className="fp-state-detail">正在定位你的足迹…</span>
                </div>
              ) : stats.located === 0 ? (
                <div className="fp-state">
                  <EmptyState
                    testId="footprint-map-empty"
                    icon={<EnvironmentOutlined aria-hidden="true" />}
                    title={hasPlannedOnly ? '还没有实际打卡的足迹' : '行程目的地还没定位到坐标'}
                    hint={
                      hasPlannedOnly
                        ? '完成行程项后这里才会亮起光点；计划中的地点不算“去过”。'
                        : '创建带目的地的行程后，这里会按坐标亮起光点。'
                    }
                    action={{ label: '去规划旅行', onClick: () => navigate('/travel') }}
                  />
                </div>
              ) : (
                <FootprintMap
                  points={visited}
                  mode={viewMode}
                  theme={themeMode}
                  onSelect={
                    viewMode === 'trip' ? (tripId) => navigate(`/trip/${tripId}`) : undefined
                  }
                  onCityClick={viewMode === 'city' ? setSelectedCity : undefined}
                  focusTripId={focusTripId}
                  playSignal={playSignal}
                  autoSpin
                  onTourStateChange={setTouring}
                />
              )}
            </div>
          </section>
        </div>
      </div>

      <CityDrawer
        city={selectedCity}
        points={visited}
        spendByTrip={spendByTrip}
        onClose={() => setSelectedCity(null)}
        onOpenTrip={(tripId) => navigate(`/trip/${tripId}`)}
        onAskAi={(question, tripId) => {
          const city = selectedCity;
          setSelectedCity(null);
          openAssistant(city ? { city, tripId: tripId ?? null } : tripId ? { tripId } : undefined);
          askAssistant({
            message: question,
            tripId: tripId ?? null,
            currentDay: useUIStore.getState().selectedDay,
            selectedElement: useUIStore.getState().selectedElement,
          });
        }}
      />
    </AppShell>
  );
}
