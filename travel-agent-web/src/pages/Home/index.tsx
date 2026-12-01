import { Fragment, useEffect, useState } from 'react';
import { App, Button, Input } from 'antd';
import {
  CloudOutlined,
  ClockCircleOutlined,
  CompassOutlined,
  EnvironmentOutlined,
  MessageOutlined,
  PlayCircleOutlined,
  ReadOutlined,
  ReloadOutlined,
  RightOutlined,
  SendOutlined,
  WalletOutlined,
} from '@ant-design/icons';
import type { CSSProperties } from 'react';
import { useNavigate } from 'react-router-dom';
import dayjs from 'dayjs';
import { getItinerary, getRouteLegs, getTripsMap } from '../../api/trip';
import { getExpenseOverview } from '../../api/expense';
import { getMemos, toggleMemo } from '../../api/memo';
import { listSchedule, type ScheduleItem } from '../../api/assistant';
import { getReminders, type ReminderBoard } from '../../api/reminder';
import { useAuthStore } from '../../store/authStore';
import { useUIStore } from '../../store/uiStore';
import { cityColor, cityCover } from '../../lib/cityColor';
import AppShell from '../../components/AppShell';
import CityDrawer from '../../components/CityDrawer';
import VoiceButton from '../../components/VoiceButton';
import Skeleton from '../../components/Skeleton';
import RunStatus from '../../components/RunStatus';
import { knownRunState } from '../../lib/runState';
import {
  footprintStats,
  orderedFootprints,
  tripDays,
  visitedPoints,
} from '../../components/FootprintMap/footprintData';
import type { ItineraryItem, RouteLeg, TripMapPoint } from '../../types/trip';
import type { ExpenseOverview } from '../../types/expense';
import type { Memo } from '../../types/memo';
import './home.css';

/** 各模块中文名：失败时要指名道姓，不能只说「部分内容」 */
const MODULE_LABELS: Record<string, string> = {
  footprint: '足迹与行程',
  expense: '本月支出',
  memos: '备忘',
  schedule: '日程',
  reminders: '提醒',
};

const LOAD_FAILED_STATE = knownRunState('resource', 'error');

const WEEKDAYS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六'];

const ITEM_TYPE_LABELS: Record<string, string> = {
  attraction: '景点',
  restaurant: '餐饮',
  hotel: '住宿',
  transport: '交通',
};

type CSSVars = CSSProperties & Record<'--dot', string>;

function money(value: number): string {
  return `¥${(Math.round(value * 100) / 100).toLocaleString('zh-CN', {
    maximumFractionDigits: 2,
  })}`;
}

/** 后端时间可能是 HH:mm、HH:mm:ss 或带日期的 ISO，展示与计算统一取 HH:mm */
function clockOf(time: string | null | undefined): string {
  if (!time) return '';
  const iso = /T(\d{2}:\d{2})/.exec(time);
  if (iso) return iso[1];
  const short = /^(\d{2}:\d{2})/.exec(time);
  if (short) return short[1];
  return time.slice(0, 5);
}

function minutesOf(time: string | null): number | null {
  const clock = clockOf(time);
  if (!clock) return null;
  const [hour, minute] = clock.split(':').map(Number);
  if (Number.isNaN(hour) || Number.isNaN(minute)) return null;
  return hour * 60 + minute;
}

/** 「小龙坎火锅（春熙路店）」→ 主标题 + 门店/口味补充，标题不再把括号挤成两行 */
function titleParts(title: string): { main: string; sub: string } {
  const match = /^(.+?)（(.+)）$/.exec(title);
  return match ? { main: match[1], sub: match[2] } : { main: title, sub: '' };
}

function dateRange(start: string | null, end: string | null): string {
  if (!start) return '日期待定';
  const startDate = dayjs(start);
  const endDate = dayjs(end ?? start);
  const sameYear = startDate.year() === endDate.year();
  const thisYear = startDate.year() === dayjs().year();
  const left = thisYear ? startDate.format('M月D日') : startDate.format('YYYY年M月D日');
  const right = sameYear ? endDate.format('M月D日') : endDate.format('YYYY年M月D日');
  return `${left} – ${right}`;
}

/**
 * 首页（方案 §8.2）：只回答三个问题 ——
 * 1) 我今天需要做什么；2) 我下一次旅行是什么；3) 现在有什么要处理。
 * 首屏不再放地图与诊断信息：足迹摘要直接给出城市与出行次数。
 */
export default function Home() {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const user = useAuthStore((s) => s.user);

  const [prompt, setPrompt] = useState('');
  const [mapPoints, setMapPoints] = useState<TripMapPoint[] | null>(null);
  const [overview, setOverview] = useState<ExpenseOverview | null>(null);
  const [memos, setMemos] = useState<Memo[]>([]);
  const [schedule, setSchedule] = useState<ScheduleItem[]>([]);
  const [reminderBoard, setReminderBoard] = useState<ReminderBoard | null>(null);
  const [statsLoading, setStatsLoading] = useState(true);
  /** 加载失败的业务模块：失败要显示「—」，不能被降级成 0 或「暂无数据」（P0-04） */
  const [failed, setFailed] = useState<string[]>([]);
  const [reloadKey, setReloadKey] = useState(0);
  const [selectedCity, setSelectedCity] = useState<string | null>(null);
  /**
   * 今日时间线的数据源：带 tripId 一起存，行程切换后旧数据不会被误用到新行程上。
   * 失败时保持空数组，由日程/备忘兜底，不把整页打成错误。
   */
  const [timeline, setTimeline] = useState<{
    tripId: number;
    items: ItineraryItem[];
    legs: RouteLeg[];
  } | null>(null);
  const setRemindersOpen = useUIStore((s) => s.setRemindersOpen);
  const openAssistant = useUIStore((s) => s.openAssistant);
  const askAssistant = useUIStore((s) => s.askAssistant);
  const reminderCount = reminderBoard?.count ?? 0;
  const failedModule = (key: string) => failed.includes(key);
  /** 失败模块的中文清单：局部失败要能看出「哪几块」没加载出来 */
  const failedLabels = failed.map((key) => MODULE_LABELS[key] ?? key).join('、');

  useEffect(() => {
    let alive = true;
    // 每个模块单独记录成败：一个接口失败不能拖垮整页，也不能伪装成「空」
    const failures: string[] = [];
    const safe = <T,>(key: string, p: Promise<T>, fallback: T): Promise<T> =>
      p.catch(() => {
        failures.push(key);
        return fallback;
      });
    Promise.all([
      safe('footprint', getTripsMap(), []),
      safe('expense', getExpenseOverview(), null),
      safe('memos', getMemos(), []),
      safe('schedule', listSchedule(), []),
      safe('reminders', getReminders(), null),
    ]).then(([mp, ov, mm, sc, rem]) => {
      if (!alive) return;
      setMapPoints(mp);
      setOverview(ov);
      setMemos(mm);
      setSchedule(sc);
      setReminderBoard(rem);
      setFailed(failures);
      setStatsLoading(false);
    });
    return () => {
      alive = false;
    };
  }, [reloadKey]);

  /** 重试入口：先切回加载态再自增信号（事件处理器里同步 setState 是安全的） */
  const reload = () => {
    setStatsLoading(true);
    setReloadKey((v) => v + 1);
  };

  const today = dayjs().format('YYYY-MM-DD');
  const now = dayjs();
  const currentMinutes = now.hour() * 60 + now.minute();
  const openMemos = memos.filter((m) => !m.done);
  const todaySchedule = schedule
    .filter((s) => s.date === today && !s.done)
    .sort((a, b) => (a.time ?? '').localeCompare(b.time ?? ''));

  const allPoints = mapPoints ?? [];
  // 足迹只认真实打卡：未来/计划行程绝不能算成「去过」
  const visitedMapPoints = visitedPoints(allPoints);
  const stats = footprintStats(visitedMapPoints);
  const recentFootprints = orderedFootprints(visitedMapPoints);

  /** tripId -> 实际记账金额，用于城市详情里的「计划 vs 实际」 */
  const spendByTrip: Record<number, number> = {};
  (overview?.byTrip ?? []).forEach((t) => {
    if (t.tripId > 0) spendByTrip[t.tripId] = Number(t.total ?? 0);
  });

  const activeTrips = allPoints.filter((p) => p.phase !== 'CANCELLED' && p.startDate);

  // 下一次旅行：进行中优先，其次按出发时间最近的未来行程
  const ongoingTrip = activeTrips.find(
    (p) => p.startDate! <= today && (p.endDate ?? p.startDate!) >= today,
  );
  const upcomingTrip = activeTrips
    .filter((p) => p.startDate! > today)
    .sort((a, b) => a.startDate!.localeCompare(b.startDate!))[0];
  const nextTrip = ongoingTrip ?? upcomingTrip ?? null;
  const planningTrips = activeTrips
    .filter((p) => p.status === 'PLANNING')
    .sort((a, b) => (a.startDate ?? '').localeCompare(b.startDate ?? ''));

  const nextTripDays = nextTrip?.startDate
    ? dayjs(nextTrip.startDate).startOf('day').diff(dayjs(today), 'day')
    : null;
  const timelineTripId = nextTrip?.tripId ?? null;
  const todayIndex =
    nextTrip?.startDate != null
      ? Math.max(1, dayjs(today).diff(dayjs(nextTrip.startDate).startOf('day'), 'day') + 1)
      : null;
  const tripLength = nextTrip ? tripDays(nextTrip) : 0;

  // 今日行程条目：只取当前行程当天、按时间排序的真实安排
  const tripTimeline =
    timeline && nextTrip && timeline.tripId === nextTrip.tripId ? timeline : null;
  const todayItems = (tripTimeline?.items ?? [])
    .filter((item) => item.dayIndex === todayIndex)
    .sort((a, b) => (a.startTime ?? '').localeCompare(b.startTime ?? ''));
  const routeLegs = (tripTimeline?.legs ?? []).filter((leg) => leg.dayIndex === todayIndex);
  const remainingStops = todayItems.filter(
    (item) => item.status !== 'COMPLETED' && item.status !== 'SKIPPED',
  ).length;
  const pendingStops = todayItems.filter(
    (item) => item.status !== 'COMPLETED' && item.status !== 'SKIPPED',
  );
  // 下一站 = 第一个还没到点的待办；都已过点时才退回第一个待办
  const nextStop =
    pendingStops.find((item) => (minutesOf(item.startTime) ?? 0) >= currentMinutes) ??
    pendingStops[0];
  const minutesToNext = nextStop ? minutesOf(nextStop.startTime) : null;
  const nextStopIn = minutesToNext == null ? null : Math.round(minutesToNext - currentMinutes);
  /** 「现在」标记插在第一个尚未开始的站点之前；没有未来站点时放在末尾 */
  const firstFutureIndex = todayItems.findIndex((item) => {
    const start = minutesOf(item.startTime);
    return start != null && start > currentMinutes;
  });
  const nowPosition =
    ongoingTrip != null && todayItems.length > 0
      ? firstFutureIndex === -1
        ? todayItems.length
        : firstFutureIndex
      : -1;

  const failedExpense = failedModule('expense');
  const failedReminders = failedModule('reminders');
  const failedSchedule = failedModule('schedule');
  const failedFootprint = failedModule('footprint');

  /** 今日安排数量：行程条目优先，没有行程时退回日程 */
  const todayCount = todayItems.length > 0 ? todayItems.length : todaySchedule.length;

  useEffect(() => {
    if (!timelineTripId) return;
    let alive = true;
    // 路线段属于增强信息：失败只让转场行消失，不阻断时间线
    Promise.all([
      getItinerary(timelineTripId).catch(() => [] as ItineraryItem[]),
      getRouteLegs(timelineTripId).catch(() => [] as RouteLeg[]),
    ]).then(([items, legs]) => {
      if (!alive) return;
      setTimeline({ tripId: timelineTripId, items: items ?? [], legs: legs ?? [] });
    });
    return () => {
      alive = false;
    };
    // timelineTripId 已把 nextTrip 收敛成一个稳定值；reloadKey 变化时一并重拉
  }, [timelineTripId, reloadKey]);

  /**
   * 首屏命令输入不再跳独立助手页：打开右侧抽屉并把这句话发出去。
   * 与旧 /assistant?q= 共用同一条发送链路，避免两套对话状态。
   */
  const ask = (value?: string) => {
    const p = (value ?? prompt).trim();
    if (!p) {
      message.warning('告诉我你想完成什么');
      return;
    }
    openAssistant();
    askAssistant({
      message: p,
      tripId: null,
      currentDay: useUIStore.getState().selectedDay,
      selectedElement: useUIStore.getState().selectedElement,
    });
    setPrompt('');
  };
  const send = (value?: string) => ask(value);

  /** 首页待办卡：直接勾选完成，和备忘模块共用同一份数据 */
  const onToggleMemo = async (memo: Memo) => {
    try {
      const updated = await toggleMemo(memo.id);
      setMemos((prev) => prev.map((m) => (m.id === memo.id ? updated : m)));
    } catch (error) {
      message.error(error instanceof Error ? error.message : '更新备忘失败');
    }
  };

  const dayList: string[] = [];
  if (nextTrip?.startDate && tripLength > 0) {
    const start = dayjs(nextTrip.startDate).startOf('day');
    const count = Math.min(tripLength, 4);
    for (let i = 0; i < count; i += 1) {
      const date = start.add(i, 'day');
      dayList.push(date.format('M/D'));
    }
  }

  return (
    <AppShell active="home">
      <div className="dash-wrap home-page">
        <div className="dash-greeting">
          <div>
            <h1>
              {now.hour() < 12 ? '早上好' : now.hour() < 18 ? '下午好' : '晚上好'}，
              {user?.nickname ?? user?.username ?? '朋友'}
            </h1>
            <div className="dg-date">
              {now.format('YYYY年M月D日')} {WEEKDAYS[now.day()]}{' '}
              {now.hour() < 12 ? '上午' : now.hour() < 18 ? '下午' : '晚上'} {now.hour() % 12 || 12}
              :{String(now.minute()).padStart(2, '0')}
            </div>
          </div>
        </div>

        {/* 全局命令输入：首屏唯一的主输入 */}
        <div className="k-card hm-composer fade-up">
          <div className="hm-composer-row">
            <MessageOutlined className="hm-composer-icon" aria-hidden="true" />
            <Input
              value={prompt}
              onChange={(e) => setPrompt(e.target.value)}
              placeholder="告诉我你想完成什么……"
              onPressEnter={() => send()}
              variant="borderless"
              aria-label="告诉 AI 你想完成什么"
            />
            <div className="hm-mic">
              <VoiceButton onText={(t) => setPrompt(t)} />
            </div>
            <Button
              className="hm-send"
              type="primary"
              icon={<SendOutlined />}
              onClick={() => send()}
              disabled={!prompt.trim()}
              aria-label="发送给 AI 助手"
            />
          </div>
          <div className="hm-chips" role="group" aria-label="常用旅行任务">
            <button
              type="button"
              className="hm-chip"
              onClick={() => navigate('/planner')}
              data-testid="home-quick-plan"
            >
              <CompassOutlined aria-hidden="true" /> 规划旅行
            </button>
            <button
              type="button"
              className="hm-chip"
              onClick={() => ask('明天下雨，帮我根据天气调整行程安排')}
              data-testid="home-quick-weather"
            >
              <CloudOutlined aria-hidden="true" /> 根据天气调整
            </button>
            <button
              type="button"
              className="hm-chip"
              onClick={() => navigate('/expenses?action=new')}
              data-testid="home-quick-expense"
            >
              <WalletOutlined aria-hidden="true" /> 记一笔消费
            </button>
            <button
              type="button"
              className="hm-chip"
              onClick={() => ask('查询旅行攻略：目的地有什么值得去的地方？')}
              data-testid="home-quick-guide"
            >
              <ReadOutlined aria-hidden="true" /> 查询攻略
            </button>
          </div>
        </div>

        {/* 局部失败：页面按「部分成功」（partial）表达——成功模块照常可用，失败模块指名道姓（P0-04） */}
        {!statsLoading && failed.length > 0 && (
          <div className="run-state-block run-state-block--warn fade-up" role="alert">
            <RunStatus
              status="partial"
              text="部分内容加载失败"
              detail={`${failedLabels}暂时没加载出来；标有「加载失败」的指标与被影响的卡片暂时不可信，其余模块仍可正常使用。`}
              actions={[{ label: '重试', onClick: reload, testId: 'home-retry' }]}
              testId="home-partial-error"
            />
          </div>
        )}

        {/* ① 今天要做什么 */}
        <section className="k-card hm-today fade-up" data-testid="home-today">
          <div className="hm-today-head">
            {nextTrip && todayItems.length > 0 && (
              <span className="k-badge k-badge--solid-green">
                {nextTrip.name ?? nextTrip.destination ?? '行程'}
              </span>
            )}
            <h2 className="k-title-2">今天要做什么</h2>
            <span className="hm-today-meta">
              {todayItems.length > 0
                ? `第 ${todayIndex} 天，还剩 ${remainingStops} 站`
                : todaySchedule.length > 0
                  ? `今日日程 ${todaySchedule.length} 项`
                  : '今天还没有安排'}
            </span>
            <button
              type="button"
              className="k-link hm-today-all"
              onClick={() =>
                nextTrip ? navigate(`/trip/${nextTrip.tripId}`) : navigate('/travel')
              }
            >
              全部日程
            </button>
          </div>

          {todayItems.length > 0 ? (
            <div className="hm-timeline">
              {todayItems.map((item, index) => {
                const isDone = item.status === 'COMPLETED' || item.status === 'SKIPPED';
                const isNext = nextStop != null && item.id === nextStop.id;
                const leg =
                  routeLegs.find((entry) => entry.toItemId === item.id) ??
                  routeLegs.find((entry) => entry.sequence === index);
                return (
                  <Fragment key={item.id ?? `${item.title}-${index}`}>
                    {index > 0 && (
                      <div className="hm-leg" aria-hidden="true">
                        <span className="hm-leg-distance">
                          {leg?.distanceKm != null ? `${leg.distanceKm} km` : ''}
                        </span>
                        <span className="hm-leg-track">
                          <span className={`hm-track-seg ${isDone ? 'is-done' : ''}`} />
                        </span>
                        <span className="hm-leg-mode">
                          {leg?.driveMinutes != null
                            ? `打车 ${leg.driveMinutes} 分钟`
                            : leg?.walkMinutes != null
                              ? `步行 ${leg.walkMinutes} 分钟`
                              : ''}
                        </span>
                      </div>
                    )}
                    {nowPosition === index && <NowColumn minute={currentMinutes} />}
                    <div
                      className={`hm-stop ${isDone ? 'is-done' : ''} ${isNext ? 'is-next' : ''}`}
                    >
                      <span className="hm-stop-time">{clockOf(item.startTime) || '全天'}</span>
                      <span className="hm-track">
                        <span className={`hm-track-seg ${isDone ? 'is-done' : ''}`} />
                        <span
                          className={`hm-node ${isDone ? 'is-done' : ''} ${isNext ? 'is-next' : ''}`}
                        />
                        <span className={`hm-track-seg ${isDone ? 'is-done' : ''}`} />
                      </span>
                      <span className="hm-stop-title">{titleParts(item.title).main}</span>
                      <span className="hm-stop-sub">
                        {item.description?.trim() ||
                          titleParts(item.title).sub ||
                          ITEM_TYPE_LABELS[item.itemType] ||
                          '行程安排'}
                      </span>
                      {isNext && nextStopIn != null && ongoingTrip && (
                        <span className="k-badge k-badge--green">
                          {nextStopIn > 0 ? `下一站，${nextStopIn} 分钟后` : '下一站，即将开始'}
                        </span>
                      )}
                    </div>
                  </Fragment>
                );
              })}
              {nowPosition === todayItems.length && <NowColumn minute={currentMinutes} />}
            </div>
          ) : todaySchedule.length > 0 ? (
            <div className="hm-agenda">
              {todaySchedule.map((entry) => (
                <div className="hm-agenda-row" key={entry.id}>
                  <span className="hm-agenda-time">{clockOf(entry.time) || '全天'}</span>
                  <span className="hm-agenda-title">{entry.title}</span>
                  <span className="k-badge">日程</span>
                </div>
              ))}
            </div>
          ) : (
            <div className="hm-timeline-empty">
              今天没有安排。
              <button type="button" className="k-link" onClick={() => navigate('/travel')}>
                去规划一次旅行
              </button>
            </div>
          )}

          {openMemos.length > 0 && (
            <div className="hm-memos">
              <span className="hm-memos-label">备忘</span>
              {openMemos.slice(0, 4).map((m) => (
                <label className="hm-memo" key={m.id}>
                  <input
                    type="checkbox"
                    checked={m.done}
                    onChange={() => onToggleMemo(m)}
                    aria-label={`完成备忘：${m.content}`}
                  />
                  <span>{m.content}</span>
                </label>
              ))}
              <button type="button" className="k-link" onClick={() => navigate('/memos')}>
                全部待办
              </button>
            </div>
          )}
        </section>

        {/* ② 下一次旅行 + ③ 待处理 */}
        <div className="hm-cards">
          <section className="k-card hm-trip fade-up" data-testid="home-next-trip">
            {nextTrip ? (
              <>
                <div className="hm-trip-body">
                  <div className="hm-trip-head">
                    <div>
                      <span className="hm-trip-eyebrow">
                        {ongoingTrip ? '正在进行' : '下一次旅行'}
                      </span>
                      <h2 className="hm-trip-title">
                        {nextTrip.name ?? nextTrip.destination ?? '未命名行程'}
                      </h2>
                      <div className="hm-trip-meta">
                        <span>{nextTrip.destination ?? '未设置'}</span>
                        <span className="k-divider-v" aria-hidden="true" />
                        <span>{dateRange(nextTrip.startDate, nextTrip.endDate)}</span>
                        <span className="k-divider-v" aria-hidden="true" />
                        <span>{tripLength} 天</span>
                        {ongoingTrip && todayIndex != null && (
                          <>
                            <span className="k-divider-v" aria-hidden="true" />
                            <span>第 {todayIndex} 天</span>
                          </>
                        )}
                      </div>
                    </div>
                    <Button
                      type="primary"
                      onClick={() => navigate(`/trip/${nextTrip.tripId}`)}
                      data-testid="home-open-trip"
                    >
                      查看行程
                    </Button>
                  </div>

                  <div className="hm-trip-days" aria-hidden="true">
                    {dayList.map((label, index) => {
                      const isToday = ongoingTrip != null && index + 1 === todayIndex;
                      const done = ongoingTrip != null && index + 1 < (todayIndex ?? 0);
                      return (
                        <div className="hm-day" key={label}>
                          <span className="hm-day-track">
                            <span className={`hm-day-seg ${done ? 'is-done' : ''}`} />
                            <span
                              className={`hm-day-node ${done ? 'is-done' : ''} ${isToday ? 'is-today' : ''}`}
                            />
                            <span className={`hm-day-seg ${done ? 'is-done' : ''}`} />
                          </span>
                          <span className={`hm-day-label ${isToday ? 'is-today' : ''}`}>
                            第 {index + 1} 天 · {isToday ? '今天' : label}
                          </span>
                        </div>
                      );
                    })}
                  </div>

                  <div className="hm-trip-budget">
                    <div className="hm-trip-budget-line">
                      <span>已花</span>
                      <b>{money(spendByTrip[nextTrip.tripId] ?? 0)}</b>
                      <span>预算 {money(nextTrip.budget ?? 0)}</span>
                      <span style={{ marginLeft: 'auto' }}>
                        剩余{' '}
                        {money(
                          Math.max(0, (nextTrip.budget ?? 0) - (spendByTrip[nextTrip.tripId] ?? 0)),
                        )}
                      </span>
                    </div>
                    <span className="k-progress">
                      <span
                        style={{
                          width: `${
                            (nextTrip.budget ?? 0) > 0
                              ? Math.min(
                                  100,
                                  ((spendByTrip[nextTrip.tripId] ?? 0) / (nextTrip.budget ?? 1)) *
                                    100,
                                )
                              : 0
                          }%`,
                          color: 'var(--ok)',
                        }}
                      />
                    </span>
                  </div>
                </div>

                <div
                  className="hm-trip-cover"
                  style={{
                    background: cityCover(cityColor(nextTrip.destination, nextTrip.tripId)),
                  }}
                >
                  <span className="hm-cover-badge">
                    {ongoingTrip
                      ? `正在进行 · 第 ${todayIndex} 天`
                      : nextTripDays == null
                        ? '待出发'
                        : nextTripDays <= 0
                          ? '今天出发'
                          : `${nextTripDays} 天后出发`}
                  </span>
                  <span className="hm-cover-text">
                    <span className="hm-cover-city">{nextTrip.destination ?? '旅行'}</span>
                    <span className="hm-cover-sub">
                      {nextStop?.title ?? '把下一段行程交给 AI 一起排'}
                    </span>
                  </span>
                </div>
              </>
            ) : failedFootprint ? (
              <div className="hm-trip-empty">
                <RunStatus
                  status={LOAD_FAILED_STATE}
                  text="行程数据加载失败"
                  detail="重试后再看你的下一次旅行。"
                  size="sm"
                  actions={[{ label: '重试', onClick: reload, testId: 'home-next-trip-retry' }]}
                />
              </div>
            ) : (
              <div className="hm-trip-empty">
                <div>
                  <span className="hm-trip-eyebrow">下一次旅行</span>
                  <h2 className="hm-trip-title">还没有安排中的旅行</h2>
                  <div className="hm-trip-meta">
                    说出目的地和天数，AI 会给出路线、预算与风险，再交给你确认。
                  </div>
                </div>
                <Button
                  type="primary"
                  onClick={() => navigate('/planner')}
                  data-testid="home-plan-first"
                >
                  规划第一次旅行
                </Button>
              </div>
            )}
          </section>

          <section className="k-card hm-pending fade-up" data-testid="home-todo">
            <div className="hm-pending-head">
              <h2 className="k-title-2">待处理</h2>
              <button type="button" className="k-link" onClick={() => setRemindersOpen(true)}>
                全部提醒
              </button>
            </div>

            <button
              type="button"
              className="hm-pending-row"
              onClick={() => navigate('/travel')}
              data-testid="pending-plans"
            >
              <span className="hm-pending-num">{failedFootprint ? '—' : planningTrips.length}</span>
              <span className="hm-pending-main">
                <span className="hm-pending-label">个方案待确认</span>
                {planningTrips[0] ? (
                  <span className="hm-pending-sub">
                    <span className="k-badge k-badge--solid-blue">
                      {planningTrips[0].name ?? planningTrips[0].destination}
                    </span>
                    <span>{dateRange(planningTrips[0].startDate, planningTrips[0].endDate)}</span>
                  </span>
                ) : (
                  <span className="hm-pending-sub">没有等你确认的方案</span>
                )}
              </span>
              <RightOutlined className="hm-pending-arrow" aria-hidden="true" />
            </button>

            <button type="button" className="hm-pending-row" onClick={() => setRemindersOpen(true)}>
              <span className="hm-pending-num">{failedReminders ? '—' : reminderCount}</span>
              <span className="hm-pending-main">
                <span className="hm-pending-label">个提醒待处理</span>
                {reminderBoard && reminderBoard.items.length > 0 ? (
                  <span className="hm-pending-detail">
                    {reminderBoard.items.slice(0, 2).map((item) => (
                      <span key={`${item.type}-${item.refId}`}>
                        <ClockCircleOutlined aria-hidden="true" /> {item.title}
                      </span>
                    ))}
                  </span>
                ) : (
                  <span className="hm-pending-sub">最近没有需要处理的提醒</span>
                )}
              </span>
              <RightOutlined className="hm-pending-arrow" aria-hidden="true" />
            </button>
          </section>
        </div>

        {/* ④ 今日概览：一行指标 + 紧凑命令菜单 */}
        <section className="k-card hm-stats fade-up" data-testid="home-overview">
          <div className="hm-stats-items">
            <div className="k-stat">
              <span className="k-stat-num">
                {statsLoading ? (
                  <Skeleton.Text width={46} height={18} />
                ) : failedSchedule ? (
                  '—'
                ) : (
                  todayCount
                )}
                <small>项</small>
              </span>
              <span className="k-stat-label">今日安排{failedSchedule ? ' · 加载失败' : ''}</span>
            </div>
            <span className="k-divider-v" aria-hidden="true" />
            <div className="k-stat">
              <span className="k-stat-num">
                {statsLoading ? (
                  <Skeleton.Text width={64} height={18} />
                ) : failedExpense ? (
                  '—'
                ) : (
                  money(overview?.monthSpent ?? 0)
                )}
              </span>
              <span className="k-stat-label">本月支出{failedExpense ? ' · 加载失败' : ''}</span>
            </div>
            <span className="k-divider-v" aria-hidden="true" />
            <div className="k-stat">
              <span className="k-stat-num">
                {statsLoading ? (
                  <Skeleton.Text width={36} height={18} />
                ) : failedReminders ? (
                  '—'
                ) : (
                  reminderCount
                )}
                <small>项</small>
              </span>
              <span className="k-stat-label">待提醒{failedReminders ? ' · 加载失败' : ''}</span>
            </div>
          </div>
          <div className="hm-stats-actions">
            <button
              type="button"
              className="k-btn-outline"
              onClick={() => navigate('/expenses?action=new')}
            >
              <WalletOutlined aria-hidden="true" /> 记一笔
            </button>
            <button
              type="button"
              className="k-btn-outline"
              onClick={() => navigate('/footprint?action=new')}
            >
              <EnvironmentOutlined aria-hidden="true" /> 添加足迹
            </button>
            <button type="button" className="k-btn-outline" onClick={() => navigate('/travel')}>
              <CompassOutlined aria-hidden="true" /> 旅行计划
            </button>
          </div>
        </section>

        {/* ⑤ 足迹摘要：城市出行次数与回放入口，不再用空地图占据首屏 */}
        <section className="k-card hm-foot fade-up" data-testid="home-footprint">
          <div className="hm-foot-head">
            <div className="hm-foot-title">
              <h2 className="k-title-2">我的足迹</h2>
              {!failedFootprint && stats.trips > 0 && (
                <div className="hm-foot-meta">
                  <span>已打卡 {stats.cities} 座城市</span>
                  <span className="k-divider-v" aria-hidden="true" />
                  <span>{stats.trips} 次出行</span>
                  <span className="k-divider-v" aria-hidden="true" />
                  <span>{stats.days} 天</span>
                </div>
              )}
            </div>
            <div className="hm-foot-actions">
              <button
                type="button"
                className="k-btn-outline"
                onClick={() => navigate('/footprint')}
              >
                <PlayCircleOutlined aria-hidden="true" /> 回放足迹
              </button>
              <button type="button" className="k-link" onClick={() => navigate('/footprint')}>
                查看全部
              </button>
            </div>
          </div>

          {failedFootprint ? (
            <RunStatus
              status={LOAD_FAILED_STATE}
              text="足迹数据暂时没加载出来。"
              detail="重试后再看足迹；行程列表不受影响。"
              size="sm"
              actions={[
                {
                  label: '重试',
                  icon: <ReloadOutlined aria-hidden="true" />,
                  onClick: reload,
                  testId: 'home-footprint-retry',
                },
                { label: '查看行程', onClick: () => navigate('/travel') },
              ]}
            />
          ) : mapPoints === null ? (
            <RunStatus status="loading" text="正在定位目的地…" size="sm" />
          ) : visitedMapPoints.length === 0 ? (
            <div className="hm-foot-empty" data-testid="home-footprint-empty">
              <div className="hm-foot-empty-main">
                <b>还没有已打卡的足迹</b>
                <span>旅行结束后把地点标记为已到访，足迹会出现在这里。</span>
              </div>
              <Button
                type="primary"
                onClick={() => navigate('/planner')}
                data-testid="home-footprint-empty-plan"
              >
                规划第一次旅行
              </Button>
            </div>
          ) : (
            <div className="hm-foot-strip">
              {recentFootprints.slice(-4).map((point, index) => {
                const city = (point.destination ?? point.name ?? '未命名').trim() || '未命名';
                const color = cityColor(city, point.tripId);
                const dotStyle: CSSVars = { '--dot': color };
                const days = tripDays(point);
                const start = point.startDate ? dayjs(point.startDate) : null;
                return (
                  <Fragment key={point.tripId}>
                    {index > 0 && <span className="hm-fp-gap" aria-hidden="true" />}
                    <button
                      type="button"
                      className="hm-fp-group"
                      onClick={() => setSelectedCity(city)}
                    >
                      <span className="hm-fp-dots" style={dotStyle} aria-hidden="true">
                        {Array.from({ length: Math.min(4, days) }).map((_, dotIndex) => (
                          <Fragment key={dotIndex}>
                            {dotIndex > 0 && <span className="hm-fp-link" />}
                            <span className="hm-fp-dot" />
                          </Fragment>
                        ))}
                      </span>
                      <span className="hm-fp-city">
                        {city}
                        {point.phase === 'ONGOING' && (
                          <span className="k-badge k-badge--green">进行中</span>
                        )}
                      </span>
                      <span className="hm-fp-meta">
                        {start ? `${start.format('YYYY年M月')}` : '日期待定'}
                        <span className="k-divider-v" aria-hidden="true" />
                        {days} 天
                      </span>
                    </button>
                  </Fragment>
                );
              })}
            </div>
          )}
        </section>
      </div>

      <CityDrawer
        city={selectedCity}
        points={visitedMapPoints}
        spendByTrip={spendByTrip}
        onClose={() => setSelectedCity(null)}
        onOpenTrip={(tripId) => navigate(`/trip/${tripId}`)}
        onAskAi={(question, tripId) => {
          setSelectedCity(null);
          openAssistant(tripId ? { tripId, city: selectedCity } : undefined);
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

/** 「现在」列：进行中的一天里，用黑色双环标出当前时刻在路线上的位置 */
function NowColumn({ minute }: { minute: number }) {
  const hour = Math.floor(minute / 60);
  const minutePart = String(minute % 60).padStart(2, '0');
  return (
    <div className="hm-stop is-now">
      <span className="hm-stop-time">
        {String(hour).padStart(2, '0')}:{minutePart}
      </span>
      <span className="hm-track">
        <span className="hm-track-seg" />
        <span className="hm-node is-now" />
        <span className="hm-track-seg" />
      </span>
      <span className="hm-stop-title">现在</span>
    </div>
  );
}
