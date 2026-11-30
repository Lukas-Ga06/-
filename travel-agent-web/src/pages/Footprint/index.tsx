import { useEffect, useState } from 'react';
import { App, Button, Empty, Segmented, Spin, Tooltip } from 'antd';
import {
  AppstoreOutlined,
  ArrowLeftOutlined,
  BarChartOutlined,
  CameraOutlined,
  EnvironmentOutlined,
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

/** 城市名口径与 FootprintMap 的城市聚合、CityDrawer 的过滤保持一致 */
function cityOf(point: TripMapPoint): string {
  return (point.destination ?? point.name ?? '未命名').trim() || '未命名';
}

/** 我的足迹：全屏 3D 球体地图 + 行程列表 + 按时间回放 */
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
        <div className="fp-head">
          <Tooltip title="回到首页">
            <Button
              type="text"
              icon={<ArrowLeftOutlined />}
              onClick={() => navigate('/')}
              aria-label="回到首页"
            />
          </Tooltip>
          <div className="fp-title">
            <b>
              <GlobalOutlined aria-hidden="true" /> 旅行足迹
            </b>
            <span>
              {stats.trips === 0
                ? hasPlannedOnly
                  ? '已有行程计划，完成行程项后这里会留下真实足迹'
                  : '每次旅行都会在这里留下一个光点'
                : `去过 ${stats.cities} 个城市 · ${stats.trips} 次旅行 · ${stats.days} 天`}
            </span>
          </div>
          <div className="fp-head-actions">
            <Segmented
              aria-label="足迹查看方式"
              value={viewMode}
              onChange={(value) => setViewMode(value as ViewMode)}
              options={VIEW_OPTIONS}
              data-testid="footprint-view-switch"
            />
            <Button
              icon={<AppstoreOutlined />}
              onClick={() => navigate('/footprint/records')}
              data-testid="footprint-records-entry"
            >
              记录墙
            </Button>
            <Button
              icon={<GiftOutlined />}
              onClick={() => navigate('/footprint/wishlist')}
              data-testid="footprint-wishlist-entry"
            >
              心愿单
            </Button>
            <Button
              icon={<BarChartOutlined />}
              onClick={() => navigate('/footprint/stats')}
              data-testid="footprint-stats-entry"
            >
              统计
            </Button>
            <Button icon={<ReloadOutlined />} onClick={load} disabled={points === null && !error}>
              刷新
            </Button>
            <Button
              type="primary"
              icon={<PlayCircleOutlined />}
              onClick={replay}
              disabled={touring || stats.located === 0}
            >
              {touring ? '回放中…' : '回放足迹'}
            </Button>
          </div>
        </div>

        <div className="fp-stats">
          <div className="fp-stat">
            <span className="fs-num">{stats.trips}</span>
            <span className="fs-label">行程</span>
          </div>
          <div className="fp-stat">
            <span className="fs-num">{stats.cities}</span>
            <span className="fs-label">城市</span>
          </div>
          <div className="fp-stat">
            <span className="fs-num">{stats.days}</span>
            <span className="fs-label">旅行天数</span>
          </div>
          <div className="fp-stat">
            <span className="fs-num">¥{stats.budget.toFixed(0)}</span>
            <span className="fs-label">预算合计</span>
          </div>
          {unlocatedCount > 0 && (
            <div className="fp-stat warn">
              <span className="fs-num">{unlocatedCount}</span>
              <span className="fs-label">未定位</span>
            </div>
          )}
        </div>

        <div className="fp-body">
          <aside className="fp-aside">
            <div className="fp-aside-head">
              {asideView === 'trip'
                ? '时间线 · 由近及远'
                : asideView === 'footprint'
                  ? '到访记录 · 由近及远'
                  : '旅行日记 · 由近及远'}
            </div>
            <Segmented
              block
              size="small"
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
                  recentFirst.map((point, index) => {
                    const city = cityOf(point);
                    return (
                      <div
                        key={point.tripId}
                        className="fp-trip"
                        role="button"
                        tabIndex={0}
                        onClick={() => flyTo(point.tripId)}
                        onKeyDown={(e) => {
                          if (e.key === 'Enter' || e.key === ' ') {
                            e.preventDefault();
                            flyTo(point.tripId);
                          }
                        }}
                        title="在地图上定位"
                      >
                        <span className="ft-index">{recentFirst.length - index}</span>
                        <span className="ft-main">
                          <b>{point.destination || point.name || '未命名行程'}</b>
                          <span>
                            {tripRangeLabel(point)} · {tripDays(point)} 天
                          </span>
                        </span>
                        <span className="ft-right">
                          <span className="ft-budget">¥{(point.budget ?? 0).toFixed(0)}</span>
                          <span className="ft-actions">
                            <button
                              type="button"
                              className="ft-photo"
                              onClick={(e) => {
                                e.stopPropagation();
                                setSelectedCity(city);
                              }}
                              title={`查看${city}的照片`}
                              aria-label={`查看${city}的照片`}
                            >
                              <CameraOutlined aria-hidden="true" /> 照片
                            </button>
                            <button
                              type="button"
                              className="ft-enter"
                              onClick={(e) => {
                                e.stopPropagation();
                                navigate(`/trip/${point.tripId}`);
                              }}
                              title="进入行程"
                            >
                              <EnvironmentOutlined aria-hidden="true" /> 进入
                            </button>
                          </span>
                        </span>
                      </div>
                    );
                  })
                )}
              </>
            )}
          </aside>

          <div className="fp-main">
            {error ? (
              <div className="fp-state">
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={error} />
                <Button onClick={load}>重试</Button>
              </div>
            ) : points === null ? (
              <div className="fp-state">
                <Spin size="large" />
                <span className="fp-state-text">正在定位你的足迹…</span>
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
                onSelect={viewMode === 'trip' ? (tripId) => navigate(`/trip/${tripId}`) : undefined}
                onCityClick={viewMode === 'city' ? setSelectedCity : undefined}
                focusTripId={focusTripId}
                playSignal={playSignal}
                autoSpin
                onTourStateChange={setTouring}
              />
            )}
          </div>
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
