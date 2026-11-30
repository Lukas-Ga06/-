import { useEffect, useState } from 'react';
import { App, Button, Empty, Input, Popconfirm, Tooltip } from 'antd';
import type { CSSProperties, ReactNode } from 'react';
import {
  CalendarOutlined,
  CheckOutlined,
  ClockCircleOutlined,
  DeleteOutlined,
  PlusOutlined,
  ReloadOutlined,
  RightOutlined,
  SearchOutlined,
  StopOutlined,
  UndoOutlined,
  UserOutlined,
} from '@ant-design/icons';
import { useNavigate, useSearchParams } from 'react-router-dom';
import dayjs from 'dayjs';
import { deleteTrip, updateTripStatus } from '../../api/trip';
import { getExpenseOverview } from '../../api/expense';
import { cityColor } from '../../lib/cityColor';
import type { Trip } from '../../types/trip';
import {
  canRetry,
  errorResource,
  loadingResource,
  successOrEmpty,
  type ResourceState,
} from '../../lib/resource';
import { knownRunState } from '../../lib/runState';
import { useAuthStore } from '../../store/authStore';
import { useTripStore } from '../../store/tripStore';
import VoiceButton from '../../components/VoiceButton';
import PaginationBar from '../../components/PaginationBar';
import AppShell from '../../components/AppShell';
import RunStatus from '../../components/RunStatus';
import './travel.css';

const SUGGESTIONS = [
  '上海三日游，预算3000元，酒店离地铁近一点',
  '周末去杭州玩，2人，帮我规划一下',
  '北京亲子游，玩三天，预算6000元',
];

/** 状态筛选（方案 §8.4）：页面更名为「我的行程」后，用筛选区分待确认/将出发/进行中/已结束 */
type StatusFilter = 'ALL' | 'PLANNING' | 'UPCOMING' | 'ONGOING' | 'PAST' | 'CANCELLED';

const FILTERS: { key: StatusFilter; label: string }[] = [
  { key: 'ALL', label: '全部' },
  { key: 'PLANNING', label: '待确认' },
  { key: 'UPCOMING', label: '即将出发' },
  { key: 'ONGOING', label: '进行中' },
  { key: 'PAST', label: '已结束' },
  { key: 'CANCELLED', label: '已取消' },
];

const PAGE_SIZE = 8;

function money(value: number): string {
  return `¥${(Math.round(value * 100) / 100).toLocaleString('zh-CN', {
    maximumFractionDigits: 2,
  })}`;
}

function daysOf(trip: Trip): number {
  const start = dayjs(trip.startDate).startOf('day');
  const end = dayjs(trip.endDate).startOf('day');
  return Math.max(1, end.diff(start, 'day') + 1);
}

function rangeLabel(trip: Trip): string {
  const start = dayjs(trip.startDate);
  const end = dayjs(trip.endDate);
  const sameYear = start.year() === end.year();
  const thisYear = start.year() === dayjs().year();
  const startText = thisYear ? start.format('M月D日') : start.format('YYYY年M月D日');
  const endText = sameYear ? end.format('M月D日') : end.format('YYYY年M月D日');
  return `${startText} - ${endText}`;
}

/** 默认排序：进行中 → 待确认 → 将出发（由近到远）→ 已结束（由近到远）→ 已取消 */
function rankOf(t: Trip): number {
  if (t.phase === 'ONGOING') return 0;
  if (t.status === 'PLANNING' && t.phase !== 'CANCELLED') return 1;
  switch (t.phase) {
    case 'UPCOMING':
      return 2;
    case 'PAST':
      return 3;
    case 'CANCELLED':
      return 4;
    default:
      return 5;
  }
}

function matchesFilter(t: Trip, filter: StatusFilter): boolean {
  switch (filter) {
    case 'ALL':
      return true;
    case 'PLANNING':
      return t.status === 'PLANNING' && t.phase !== 'CANCELLED';
    case 'UPCOMING':
      return t.phase === 'UPCOMING' && t.status !== 'PLANNING';
    case 'ONGOING':
      return t.phase === 'ONGOING';
    case 'PAST':
      return t.phase === 'PAST';
    case 'CANCELLED':
      return t.phase === 'CANCELLED';
    default:
      return true;
  }
}

/** 行标题旁的状态徽标：阶段 + 待确认可以同时出现 */
function TripBadges({ trip }: { trip: Trip }) {
  const badges: ReactNode[] = [];
  if (trip.phase === 'ONGOING') {
    badges.push(
      <span className="k-badge k-badge--green" key="phase">
        进行中
      </span>,
    );
  } else if (trip.phase === 'PAST') {
    badges.push(
      <span className="k-badge" key="phase">
        已结束
      </span>,
    );
  } else if (trip.phase === 'CANCELLED') {
    badges.push(
      <span className="k-badge" key="phase">
        已取消
      </span>,
    );
  } else if (trip.phase === 'UPCOMING') {
    const label =
      trip.daysUntilStart == null
        ? '待出发'
        : trip.daysUntilStart <= 0
          ? '今天出发'
          : `${trip.daysUntilStart} 天后出发`;
    badges.push(
      <span className="k-badge k-badge--blue" key="phase">
        {label}
      </span>,
    );
  }
  if (trip.status === 'PLANNING' && trip.phase !== 'CANCELLED') {
    badges.push(
      <span className="k-badge" key="planning">
        <ClockCircleOutlined aria-hidden="true" /> 待确认
      </span>,
    );
  }
  return <>{badges}</>;
}

type CSSVars = CSSProperties & Record<'--dot', string>;

/** 日程进度：每个点代表一天，进行中行程用「今天」双环标出位置 */
function TripTimeline({ trip }: { trip: Trip }) {
  const start = dayjs(trip.startDate).startOf('day');
  const total = daysOf(trip);
  const indexes =
    total <= 5
      ? Array.from({ length: total }, (_, i) => i)
      : [0, Math.round((total - 1) / 2), total - 1];
  const today = dayjs().startOf('day');
  const color = cityColor(trip.destination, trip.id);
  const ongoing = trip.phase === 'ONGOING';
  const planned = trip.phase === 'UPCOMING';
  const dotStyle: CSSVars = { '--dot': color };

  const segmentClass = (index: number): string => {
    if (planned) return 'is-dashed';
    if (!ongoing) return '';
    return start.add(index, 'day').isAfter(today, 'day') ? '' : 'is-elapsed';
  };

  return (
    <span className="tr-days" aria-hidden="true">
      {indexes.map((index, position) => {
        const date = start.add(index, 'day');
        const isToday = ongoing && date.isSame(today, 'day');
        const elapsed = ongoing && date.isBefore(today, 'day');
        const nextIndex = indexes[position + 1];
        return (
          <span className="tv-day" key={index} style={dotStyle}>
            <span className="tv-day-line">
              <span className={`tv-seg ${position === 0 ? 'is-hidden' : segmentClass(index)}`} />
              <span className={`tv-node ${isToday ? 'is-today' : elapsed ? 'is-elapsed' : ''}`} />
              <span
                className={`tv-seg ${position === indexes.length - 1 ? 'is-hidden' : nextIndex == null ? '' : segmentClass(nextIndex)}`}
              />
            </span>
            <span className={`tv-date ${isToday ? 'is-today' : ''}`}>
              {isToday ? '今天' : date.format('M/D')}
            </span>
          </span>
        );
      })}
    </span>
  );
}

type RowAction = { label: string; next: string; icon: ReactNode; confirm: boolean };

function actionOf(trip: Trip): RowAction | null {
  if (trip.phase === 'CANCELLED') {
    return { label: '恢复', next: 'CONFIRMED', icon: <UndoOutlined />, confirm: false };
  }
  if (trip.phase === 'PAST') return null;
  if (trip.status === 'PLANNING') {
    return { label: '确认', next: 'CONFIRMED', icon: <CheckOutlined />, confirm: true };
  }
  return { label: '取消', next: 'CANCELLED', icon: <StopOutlined />, confirm: false };
}

/**
 * 我的行程（方案 §8.4）。
 * 页面名与内容范围对齐为「旅行计划」，待确认/即将出发/进行中/已结束靠筛选区分，
 * 每行给出日程进度与预算执行，不用点进详情才能判断行程是否还成立。
 */
export default function Travel() {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const trips = useTripStore((s) => s.trips);
  const tripsLoading = useTripStore((s) => s.tripsLoading);
  const tripsError = useTripStore((s) => s.tripsError);
  const loadTrips = useTripStore((s) => s.loadTrips);
  const user = useAuthStore((s) => s.user);
  const [text, setText] = useState('');
  const [statusBusy, setStatusBusy] = useState<number | null>(null);
  const [filter, setFilter] = useState<StatusFilter>('ALL');
  const [query, setQuery] = useState('');
  const [page, setPage] = useState(0);
  /** tripId → 已花金额；null 表示支出概览没加载出来，进度条与金额都显示「—」 */
  const [spendByTrip, setSpendByTrip] = useState<Record<number, number> | null>(null);
  const [params] = useSearchParams();
  const legacyTab = params.get('tab');

  // 旧深链兜底：足迹已独立成页，日程已并入行程详情，不能停在空壳 Tab 上
  useEffect(() => {
    if (legacyTab === 'footprint') {
      navigate('/footprint', { replace: true });
    } else if (legacyTab === 'schedule') {
      navigate('/travel', { replace: true });
    }
  }, [legacyTab, navigate]);

  useEffect(() => {
    let alive = true;
    getExpenseOverview()
      .then((overview) => {
        if (!alive) return;
        const next: Record<number, number> = {};
        (overview.byTrip ?? []).forEach((row) => {
          if (row.tripId > 0) next[row.tripId] = Number(row.total ?? 0);
        });
        setSpendByTrip(next);
      })
      .catch(() => {
        // 失败只降级为「已花未知」，不能把整张列表打成错误
        if (alive) setSpendByTrip(null);
      });
    return () => {
      alive = false;
    };
  }, []);

  // 列表状态按统一模型区分：加载中 / 成功 / 空 / 失败（P0-04）；七态经 toRunState('resource')
  const tripsResource: ResourceState<Trip[]> = tripsError
    ? errorResource<Trip[]>(tripsError, { previous: trips })
    : tripsLoading
      ? loadingResource<Trip[]>(trips)
      : successOrEmpty(trips);
  const tripsRunState = knownRunState('resource', tripsResource.status);

  const keyword = query.trim().toLowerCase();
  const filtered = trips
    .filter((t) => matchesFilter(t, filter))
    .filter((t) => {
      if (!keyword) return true;
      const haystack = [t.name, t.destination, t.startDate, t.endDate]
        .filter(Boolean)
        .join(' ')
        .toLowerCase();
      return haystack.includes(keyword);
    })
    .sort((a, b) => {
      const diff = rankOf(a) - rankOf(b);
      if (diff !== 0) return diff;
      const aDate = a.startDate ?? '';
      const bDate = b.startDate ?? '';
      // 已结束/已取消按「最近」在前，其余按「最早出发」在前
      return rankOf(a) >= 3 ? bDate.localeCompare(aDate) : aDate.localeCompare(bDate);
    });

  const pageCount = Math.max(1, Math.ceil(filtered.length / PAGE_SIZE));
  const safePage = Math.min(page, pageCount - 1);
  const pagedTrips = filtered.slice(safePage * PAGE_SIZE, safePage * PAGE_SIZE + PAGE_SIZE);
  const filtering = filter !== 'ALL' || keyword.length > 0;

  useEffect(() => {
    // 失败由 tripsError 渲染（带重试），这里不再弹一次性 toast 掩盖问题
    loadTrips().catch(() => {});
  }, [loadTrips]);

  // 筛选/搜索变化后回到第一页，避免停在越界页码上。
  // 在渲染期收敛（React 官方「prop/派生值变化时调整 state」写法），省一轮提交与闪帧。
  const [pageSeed, setPageSeed] = useState({ filter, keyword });
  if (pageSeed.filter !== filter || pageSeed.keyword !== keyword) {
    setPageSeed({ filter, keyword });
    setPage(0);
  }

  const start = (value?: string) => {
    const prompt = (value ?? text).trim();
    if (!prompt) {
      message.warning('先告诉我你想去哪里吧');
      return;
    }
    navigate(`/planner?prompt=${encodeURIComponent(prompt)}`);
  };

  const remove = async (id: number) => {
    try {
      await deleteTrip(id);
      message.success('已删除');
      loadTrips();
    } catch (error) {
      message.error(error instanceof Error ? error.message : '删除失败');
    }
  };

  const changeStatus = async (id: number, status: string) => {
    setStatusBusy(id);
    try {
      await updateTripStatus(id, status);
      await loadTrips();
      message.success(
        status === 'CANCELLED'
          ? '已标记为取消'
          : status === 'CONFIRMED'
            ? '行程已确认'
            : '已恢复为待确认',
      );
    } catch (error) {
      message.error(error instanceof Error ? error.message : '更新行程状态失败');
    } finally {
      setStatusBusy(null);
    }
  };

  return (
    <AppShell active="travel">
      <div className="dash-wrap travel-page">
        <div className="dash-greeting">
          <div>
            <h1>旅行计划</h1>
            <div className="dg-date">
              {user ? `${user.nickname ?? user.username} 的旅行空间 · ` : ''}
              待确认、即将出发、进行中与已结束都在这里，用筛选切换
            </div>
          </div>
          <Button
            className="tv-new-btn"
            icon={<PlusOutlined />}
            onClick={() => navigate('/planner')}
          >
            新建行程
          </Button>
        </div>

        <div className="k-card tv-composer fade-up">
          <div className="tv-composer-row">
            <Input
              className="tv-input"
              value={text}
              onChange={(e) => setText(e.target.value)}
              placeholder="例如：帮我安排一个三天的城市旅行，预算3000元，酒店离地铁近一点"
              onPressEnter={() => start()}
              suffix={<span className="tv-enter">Enter 发送</span>}
              aria-label="描述你想规划的旅行"
            />
            <div className="tv-mic">
              <VoiceButton onText={(t) => setText(t)} />
            </div>
            <Button
              className="tv-start"
              type="primary"
              icon={<CalendarOutlined />}
              onClick={() => start()}
            >
              开始规划
            </Button>
          </div>
          <div className="tv-suggestions">
            <span className="tv-suggestions-label">试试：</span>
            {SUGGESTIONS.map((s) => (
              <button key={s} type="button" className="tv-suggestion" onClick={() => setText(s)}>
                {s}
              </button>
            ))}
          </div>
        </div>

        <div className="tv-toolbar fade-up">
          <div className="k-seg" role="group" aria-label="按状态筛选行程">
            {FILTERS.map((f) => (
              <button
                key={f.key}
                type="button"
                className={`k-seg-item ${filter === f.key ? 'is-active' : ''}`}
                aria-pressed={filter === f.key}
                onClick={() => setFilter(f.key)}
              >
                {f.label}
              </button>
            ))}
          </div>
          <Input
            className="tv-search"
            allowClear
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="搜索目的地、名称或日期"
            aria-label="搜索行程"
            prefix={<SearchOutlined aria-hidden="true" />}
          />
        </div>

        {tripsResource.status === 'error' ? (
          <div className="k-card tv-state-card fade-up">
            <div role="alert">
              <RunStatus
                status={tripsRunState}
                text="行程列表加载失败"
                detail={tripsResource.message}
                testId="trips-error"
                actions={[
                  ...(canRetry(tripsResource)
                    ? [
                        {
                          label: '重试',
                          icon: <ReloadOutlined aria-hidden="true" />,
                          onClick: () => loadTrips().catch(() => {}),
                          testId: 'trips-retry',
                        },
                      ]
                    : []),
                  { label: '直接规划新行程', onClick: () => navigate('/planner') },
                ]}
              />
            </div>
            {tripsResource.previous && tripsResource.previous.length > 0 && (
              <div className="run-state-block-note">下面是上次加载到的结果，可能不是最新</div>
            )}
          </div>
        ) : null}

        {tripsResource.status === 'loading' && trips.length === 0 && (
          <div className="k-card tv-state-card fade-up" aria-busy="true">
            <RunStatus status={tripsRunState} text="正在加载行程…" size="sm" />
          </div>
        )}

        {tripsResource.status === 'empty' ? (
          <div className="k-card tv-state-card fade-up">
            <RunStatus
              status={tripsRunState}
              text="还没有行程"
              detail="点右上角「新建行程」，或用一句话描述你想去哪、几天、几个人。"
              testId="trips-empty"
              actions={[
                {
                  label: '规划第一次旅行',
                  onClick: () => navigate('/planner'),
                  testId: 'trips-empty-plan',
                },
              ]}
            />
          </div>
        ) : null}

        {/* 有数据但筛选后为空：说明是筛选条件的问题，不是「没有行程」 */}
        {trips.length > 0 && filtered.length === 0 && (
          <div className="k-card tv-state-card fade-up">
            <Empty
              image={Empty.PRESENTED_IMAGE_SIMPLE}
              description={
                <span>
                  没有符合条件的行程。
                  <button
                    type="button"
                    className="k-link"
                    style={{ marginLeft: 6 }}
                    onClick={() => {
                      setFilter('ALL');
                      setQuery('');
                    }}
                  >
                    清除筛选
                  </button>
                </span>
              }
            />
          </div>
        )}

        {(tripsResource.status === 'success' || tripsResource.status === 'loading') &&
        filtered.length > 0 ? (
          <section className="k-card tv-list fade-up">
            <div className="tv-list-head">
              <h2 className="k-title-2">
                我的行程
                {filtering ? (
                  <span className="tv-count"> · 筛选结果 {filtered.length} 条</span>
                ) : null}
              </h2>
              <button
                type="button"
                className="k-link tv-profile"
                onClick={() => navigate('/profile')}
              >
                <UserOutlined aria-hidden="true" /> 个人资料
              </button>
            </div>

            <div className="tv-table-head" aria-hidden="true">
              <span>行程</span>
              <span>日程</span>
              <span>已花 / 预算</span>
              <span />
            </div>

            {pagedTrips.map((t, tripIdx) => {
              const action = actionOf(t);
              const color = cityColor(t.destination, t.id);
              const spend = spendByTrip ? (spendByTrip[t.id] ?? 0) : null;
              const budget = Number(t.budget ?? 0);
              const over = spend != null && budget > 0 && spend > budget ? spend - budget : 0;
              const percent =
                spend != null && budget > 0 ? Math.min(100, (spend / budget) * 100) : 0;
              return (
                <div
                  key={t.id}
                  className="trip-row stagger-item"
                  style={{ animationDelay: `${Math.min(tripIdx * 0.06, 0.4)}s` }}
                >
                  {/* 打开详情是主区域，用真按钮承载：键盘可 Tab 到、可回车打开（P0-05） */}
                  <button
                    type="button"
                    className="tr-open"
                    onClick={() => navigate(`/trip/${t.id}`)}
                  >
                    <span className="tr-main">
                      <span className="tr-tile" style={{ background: color }}>
                        {(t.destination || '旅')[0]}
                      </span>
                      <span className="tr-copy">
                        <span className="tr-title">
                          <span className="tr-name">{t.name}</span>
                          <TripBadges trip={t} />
                        </span>
                        <span className="tr-sub">
                          {t.destination ?? '未设置'} · {rangeLabel(t)} · {daysOf(t)} 天
                          {t.partySize ? ` · ${t.partySize} 人` : ''}
                        </span>
                      </span>
                    </span>
                    <TripTimeline trip={t} />
                  </button>

                  <span className="tr-budget">
                    <span className="tv-budget-line">
                      <span className="tv-spent">{spend == null ? '¥—' : money(spend)}</span>
                      <span className="tv-budget-total">
                        / <span>{money(budget)}</span>
                      </span>
                      {over > 0 ? <span className="tv-over">超支 {money(over)}</span> : null}
                    </span>
                    <span className="k-progress">
                      <span
                        style={{
                          width: `${percent}%`,
                          color: over > 0 ? 'var(--danger)' : color,
                        }}
                      />
                    </span>
                  </span>

                  <div className="tr-right">
                    {action && (
                      <Button
                        className={action.confirm ? 'tr-actions-confirm' : undefined}
                        type={action.confirm ? 'default' : 'text'}
                        size="small"
                        loading={statusBusy === t.id}
                        icon={action.icon}
                        onClick={() => changeStatus(t.id, action.next)}
                      >
                        {action.label}
                      </Button>
                    )}
                    {/* 删除是低频动作：图标按钮 + Popconfirm，不与状态/预算抢视觉权重 */}
                    <Tooltip title="删除行程">
                      <Popconfirm
                        title="确定删除该行程？"
                        description={`「${t.name}」删除后无法恢复`}
                        okText="删除"
                        okButtonProps={{ danger: true }}
                        cancelText="取消"
                        onConfirm={() => remove(t.id)}
                      >
                        <Button
                          type="text"
                          size="small"
                          icon={<DeleteOutlined />}
                          aria-label={`删除行程 ${t.name}`}
                        />
                      </Popconfirm>
                    </Tooltip>
                    <RightOutlined className="tr-chevron" aria-hidden="true" />
                  </div>
                </div>
              );
            })}
          </section>
        ) : null}

        {/* 客户端分页：历史行程不一次性渲染，翻页只改偏移 */}
        {filtered.length > PAGE_SIZE && (
          <PaginationBar
            total={filtered.length}
            offset={safePage * PAGE_SIZE}
            limit={PAGE_SIZE}
            hasMore={(safePage + 1) * PAGE_SIZE < filtered.length}
            paged
            onPrev={() => setPage(Math.max(0, safePage - 1))}
            onNext={() => setPage(Math.min(pageCount - 1, safePage + 1))}
          />
        )}
      </div>
    </AppShell>
  );
}
