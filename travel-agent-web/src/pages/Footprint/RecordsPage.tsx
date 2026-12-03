import { useCallback, useEffect, useMemo, useReducer, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { App, Button, Dropdown, Segmented, Tooltip } from 'antd';
import {
  ArrowLeftOutlined,
  ClearOutlined,
  DownloadOutlined,
  ShareAltOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import { useNavigate, useSearchParams } from 'react-router-dom';
import AppShell from '../../components/AppShell';
import RunStatus from '../../components/RunStatus';
import type { PaginationMeta } from '../../api/client';
import { footprintExportUrl, listFootprints, listFootprintYears } from '../../api/footprint';
import type { FootprintExportFormat } from '../../api/footprint';
import type { Footprint, FootprintYearCount, ImportReport } from '../../types/footprint';
import FootprintFilters from './FootprintFilters';
import type { FootprintFilterValues } from './FootprintFilters';
import FootprintFormModal from './FootprintFormModal';
import FootprintTimeline from './FootprintTimeline';
import FootprintWaterfall from './FootprintWaterfall';
import ImportDialog from './ImportDialog';
import './gallery.css';

type RecordsView = 'waterfall' | 'timeline';

const FILTER_KEYS = ['year', 'keyword', 'province', 'city', 'tripId', 'tag'] as const;
const WATERFALL_PAGE_SIZE = 20;
const TIMELINE_PAGE_SIZE = 200;

const VIEW_OPTIONS: { value: RecordsView; label: string }[] = [
  { value: 'waterfall', label: '瀑布流' },
  { value: 'timeline', label: '时间线' },
];

function parsePositiveInteger(raw: string | null): number | undefined {
  if (raw === null) return undefined;
  const value = Number(raw);
  return Number.isInteger(value) && value > 0 ? value : undefined;
}

/** 筛选只从 URL 读：非法值（year=abc、year=0）整键忽略，不猜用户意图 */
function parseFilters(params: URLSearchParams): FootprintFilterValues {
  const filters: FootprintFilterValues = {};
  const year = parsePositiveInteger(params.get('year'));
  if (year !== undefined) filters.year = year;
  const tripId = parsePositiveInteger(params.get('tripId'));
  if (tripId !== undefined) filters.tripId = tripId;
  const keyword = params.get('keyword')?.trim();
  if (keyword) filters.keyword = keyword;
  const province = params.get('province')?.trim();
  if (province) filters.province = province;
  const city = params.get('city')?.trim();
  if (city) filters.city = city;
  const tag = params.get('tag')?.trim();
  if (tag) filters.tag = tag;
  return filters;
}

/** 筛选键的稳定序列化：请求去重、缓存失效都按这一个口径比较（缺省键不参与） */
function serializeFilters(filters: FootprintFilterValues): string {
  const params = new URLSearchParams();
  if (filters.year !== undefined) params.set('year', String(filters.year));
  if (filters.keyword) params.set('keyword', filters.keyword);
  if (filters.province) params.set('province', filters.province);
  if (filters.city) params.set('city', filters.city);
  if (filters.tag) params.set('tag', filters.tag);
  if (filters.tripId !== undefined) params.set('tripId', String(filters.tripId));
  return params.toString();
}

function errorText(error: unknown, fallback: string): string {
  return error instanceof Error && error.message ? error.message : fallback;
}

function assertNever(value: never): never {
  throw new Error(`未处理的状态：${String(value)}`);
}

function addUnique(list: number[], value: number): number[] {
  return list.includes(value) ? list : [...list, value];
}

function removeValue(list: number[], value: number): number[] {
  return list.filter((item) => item !== value);
}

function removeYear(
  totals: Partial<Record<number, number>>,
  year: number,
): Partial<Record<number, number>> {
  const next = { ...totals };
  delete next[year];
  return next;
}

/** 导出走浏览器直链（下载时自动带 httpOnly Cookie）；不用 axios 拉 blob */
function downloadFootprintExport(format: FootprintExportFormat) {
  const link = document.createElement('a');
  link.href = footprintExportUrl(format);
  link.download = '';
  document.body.appendChild(link);
  link.click();
  link.remove();
}

interface WaterfallState {
  items: Footprint[];
  pagination: PaginationMeta | null;
  loading: boolean;
  error: string | null;
  loadingMore: boolean;
}

type WaterfallAction =
  | { type: 'reset' }
  | { type: 'first-loaded'; items: Footprint[]; pagination: PaginationMeta | null }
  | { type: 'first-failed'; message: string }
  | { type: 'more-started' }
  | { type: 'more-loaded'; items: Footprint[]; pagination: PaginationMeta | null }
  | { type: 'more-failed' };

function waterfallReducer(state: WaterfallState, action: WaterfallAction): WaterfallState {
  switch (action.type) {
    case 'reset':
      return { items: [], pagination: null, loading: true, error: null, loadingMore: false };
    case 'first-loaded':
      return {
        items: action.items,
        pagination: action.pagination,
        loading: false,
        error: null,
        loadingMore: false,
      };
    case 'first-failed':
      return {
        items: [],
        pagination: null,
        loading: false,
        error: action.message,
        loadingMore: false,
      };
    case 'more-started':
      return { ...state, loadingMore: true };
    case 'more-loaded':
      return {
        ...state,
        items: [...state.items, ...action.items],
        pagination: action.pagination,
        loadingMore: false,
      };
    case 'more-failed':
      return { ...state, loadingMore: false };
    default:
      return assertNever(action);
  }
}

interface TimelineCache {
  key: string;
  /** 已请求过的年份：每年只请求一次，避免滚动时重复打接口 */
  requested: number[];
  loadingYears: number[];
  /** 请求失败的年份与最后一次错误：失败不伪装成空，给出重试入口 */
  failed: number[];
  failure: string | null;
  itemsByYear: Partial<Record<number, Footprint[]>>;
  /** 每年符合当前筛选条件的总条数：只用来判断「200 条上限是否截断」，不参与渲染数据 */
  totalsByYear: Partial<Record<number, number>>;
}

function emptyTimelineCache(key: string): TimelineCache {
  return {
    key,
    requested: [],
    loadingYears: [],
    failed: [],
    failure: null,
    itemsByYear: {},
    totalsByYear: {},
  };
}

/**
 * 足迹记录页：URL 是筛选与视图的唯一数据源（可整条链接分享）。
 * 视图只有「瀑布流 / 时间线」两种，取数方式不同但共用同一份筛选。
 */
export default function RecordsPage() {
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  const { message } = App.useApp();

  const filters = useMemo(() => parseFilters(searchParams), [searchParams]);
  const filterKey = useMemo(() => serializeFilters(filters), [filters]);
  // 写入（导入/编辑）要连时间线缓存一起作废：筛选没变时 FootprintTimeline 不会重新上报年份，
  // 只 bump 列表 / 年份 token 会让时间线继续显示写入前的数据。
  const [dataReloadToken, setDataReloadToken] = useState(0);
  const timelineKey = `${filterKey}#${dataReloadToken}`;
  const view: RecordsView = searchParams.get('view') === 'timeline' ? 'timeline' : 'waterfall';
  const hasFilters = FILTER_KEYS.some((key) => filters[key] !== undefined);
  const [importOpen, setImportOpen] = useState(false);
  const [editTarget, setEditTarget] = useState<{
    item: Footprint;
    focus?: 'province';
  } | null>(null);

  const applyParams = useCallback(
    (mutate: (params: URLSearchParams) => void) => {
      const next = new URLSearchParams(searchParams);
      mutate(next);
      // 只改 search、replace 前进：筛选不是浏览历史，返回键应回到上一页而不是逐个筛选回退
      setSearchParams(next, { replace: true });
    },
    [searchParams, setSearchParams],
  );

  const applyFilters = useCallback(
    (patch: Partial<FootprintFilterValues>) => {
      applyParams((params) => {
        for (const key of FILTER_KEYS) {
          if (!(key in patch)) continue;
          const value = patch[key];
          if (value === undefined || value === '') params.delete(key);
          else params.set(key, String(value));
        }
      });
    },
    [applyParams],
  );

  const clearFilters = useCallback(() => {
    applyParams((params) => {
      for (const key of FILTER_KEYS) params.delete(key);
    });
  }, [applyParams]);

  const changeView = (next: RecordsView) => {
    applyParams((params) => {
      if (next === 'timeline') params.set('view', 'timeline');
      else params.delete('view');
    });
  };

  const [years, setYears] = useState<FootprintYearCount[] | null>(null);
  const [yearsError, setYearsError] = useState<string | null>(null);
  const [yearsReloadToken, setYearsReloadToken] = useState(0);

  useEffect(() => {
    let cancelled = false;
    listFootprintYears()
      .then((rows) => {
        if (!cancelled) setYears(rows);
      })
      .catch((error: unknown) => {
        if (!cancelled) setYearsError(errorText(error, '年份加载失败'));
      });
    return () => {
      cancelled = true;
    };
  }, [yearsReloadToken]);

  const retryYears = () => {
    setYears(null);
    setYearsError(null);
    setYearsReloadToken((token) => token + 1);
  };

  const [listState, dispatchList] = useReducer(waterfallReducer, {
    items: [],
    pagination: null,
    loading: true,
    error: null,
    loadingMore: false,
  });
  const [listReloadToken, setListReloadToken] = useState(0);
  const listRequestId = useRef(0);

  useEffect(() => {
    if (view !== 'waterfall') return;
    // 自增请求号丢弃旧响应：筛选连续变化时，先发出的请求可能后到
    const requestId = ++listRequestId.current;
    dispatchList({ type: 'reset' });
    listFootprints({ ...filters, limit: WATERFALL_PAGE_SIZE, offset: 0 })
      .then((result) => {
        if (requestId !== listRequestId.current) return;
        dispatchList({ type: 'first-loaded', items: result.items, pagination: result.pagination });
      })
      .catch((error: unknown) => {
        if (requestId !== listRequestId.current) return;
        dispatchList({ type: 'first-failed', message: errorText(error, '足迹加载失败') });
      });
  }, [view, filters, listReloadToken, dispatchList]);

  const retryList = () => setListReloadToken((token) => token + 1);

  /** 列表、年份统计、时间线按年缓存是三条独立数据链路，必须一起失效才能显示写入后的数据 */
  const refreshAll = useCallback(() => {
    setListReloadToken((token) => token + 1);
    setYearsReloadToken((token) => token + 1);
    setDataReloadToken((token) => token + 1);
  }, []);

  const handleImported = useCallback(
    (report: ImportReport) => {
      if (report.dryRun) return;
      refreshAll();
    },
    [refreshAll],
  );

  /** 编辑保存后同样要刷新三条链路：省份补录会同时改动列表、年份统计与时间线 */
  const handleEdited = useCallback(() => {
    setEditTarget(null);
    refreshAll();
  }, [refreshAll]);

  const loadMore = () => {
    if (listState.loading || listState.loadingMore || !listState.pagination?.hasMore) return;
    const requestId = listRequestId.current;
    dispatchList({ type: 'more-started' });
    listFootprints({ ...filters, limit: WATERFALL_PAGE_SIZE, offset: listState.items.length })
      .then((result) => {
        if (requestId !== listRequestId.current) return;
        dispatchList({ type: 'more-loaded', items: result.items, pagination: result.pagination });
      })
      .catch((error: unknown) => {
        if (requestId !== listRequestId.current) return;
        dispatchList({ type: 'more-failed' });
        message.error(errorText(error, '加载更多失败'));
      });
  };

  const [timelineState, setTimelineState] = useState<TimelineCache>(() =>
    emptyTimelineCache(timelineKey),
  );
  // 筛选或数据版本变化后旧缓存整体作废：渲染口径直接换成新 key 的空缓存，新请求落地时再写入。
  // 不放进 effect 清理，是因为子组件 FootprintTimeline 的 effect 先于父组件执行，
  // 它在挂载时会立刻上报年份，父组件的清理会把刚发出的请求忘掉。
  const timelineCache =
    timelineState.key === timelineKey ? timelineState : emptyTimelineCache(timelineKey);

  const patchTimeline = useCallback(
    (key: string, mutate: (prev: TimelineCache) => TimelineCache) => {
      // key 对不上说明筛选或数据版本已经变了：旧响应直接丢弃，不能覆盖新口径的数据
      setTimelineState((prev) => (prev.key === key ? mutate(prev) : prev));
    },
    [],
  );

  const requestYear = useCallback(
    (year: number, force = false) => {
      if (!force && timelineCache.requested.includes(year)) return;
      const requestKey = timelineKey;
      setTimelineState((prev) => {
        const base = prev.key === requestKey ? prev : emptyTimelineCache(requestKey);
        return {
          ...base,
          requested: addUnique(base.requested, year),
          loadingYears: addUnique(base.loadingYears, year),
          failed: removeValue(base.failed, year),
        };
      });
      listFootprints({ ...filters, year, limit: TIMELINE_PAGE_SIZE })
        .then((result) => {
          patchTimeline(requestKey, (prev) => ({
            ...prev,
            loadingYears: removeValue(prev.loadingYears, year),
            itemsByYear: { ...prev.itemsByYear, [year]: result.items },
            // 分页 total 已按同一筛选口径计算，比未筛选的 /years 计数更适合判断截断
            totalsByYear:
              result.pagination === null
                ? removeYear(prev.totalsByYear, year)
                : { ...prev.totalsByYear, [year]: result.pagination.total },
            failed: removeValue(prev.failed, year),
          }));
        })
        .catch((error: unknown) => {
          patchTimeline(requestKey, (prev) => ({
            ...prev,
            loadingYears: removeValue(prev.loadingYears, year),
            // 失败年份退出已请求集合：切回瀑布流再回来（时间线重挂载）会自动重试一次
            requested: removeValue(prev.requested, year),
            failed: addUnique(prev.failed, year),
            failure: errorText(error, '足迹加载失败'),
          }));
        });
    },
    [filters, timelineKey, patchTimeline, timelineCache.requested],
  );

  const retryFailedYears = () => {
    for (const year of timelineCache.failed) requestYear(year, true);
  };

  const share = () => {
    const query = searchParams.toString();
    const link = `${window.location.origin}${window.location.pathname}${query ? `?${query}` : ''}`;
    const clipboard = navigator.clipboard;
    if (!clipboard?.writeText) {
      message.error('复制失败，请手动复制地址栏链接');
      return;
    }
    clipboard.writeText(link).then(
      () => message.success('链接已复制'),
      () => message.error('复制失败，请手动复制地址栏链接'),
    );
  };

  // URL 带 year 筛选时时间线只保留该年分节；其余年份的数据留在缓存里，切筛选后不用重拉
  const timelineYears =
    filters.year !== undefined
      ? (years ?? []).filter((entry) => entry.year === filters.year)
      : (years ?? []);

  let body: ReactNode;
  if (yearsError) {
    body = (
      <div className="fpr-state">
        <RunStatus
          status="failed"
          text="年份加载失败"
          detail={yearsError}
          actions={[{ label: '重试', onClick: retryYears, testId: 'records-years-retry' }]}
        />
      </div>
    );
  } else if (years === null) {
    body = (
      <div className="fpr-state">
        <RunStatus status="loading" size="sm" text="正在加载年份…" />
      </div>
    );
  } else if (view === 'timeline') {
    body = (
      <div className="fpr-body">
        {timelineCache.failed.length > 0 ? (
          <RunStatus
            status="failed"
            text={`${timelineCache.failed.join('、')} 年足迹加载失败`}
            detail={timelineCache.failure ?? undefined}
            actions={[
              { label: '重试', onClick: retryFailedYears, testId: 'records-timeline-retry' },
            ]}
          />
        ) : null}
        <FootprintTimeline
          key={timelineKey}
          years={timelineYears}
          itemsByYear={timelineCache.itemsByYear}
          totalsByYear={timelineCache.totalsByYear}
          loadingYears={timelineCache.loadingYears}
          onYearVisible={requestYear}
          onEdit={(item) => setEditTarget({ item })}
        />
      </div>
    );
  } else if (listState.error) {
    body = (
      <div className="fpr-state">
        <RunStatus
          status="failed"
          text="足迹加载失败"
          detail={listState.error}
          actions={[{ label: '重试', onClick: retryList, testId: 'records-list-retry' }]}
        />
      </div>
    );
  } else if (listState.loading) {
    body = (
      <div className="fpr-state">
        <RunStatus status="loading" text="正在加载足迹…" />
      </div>
    );
  } else if (listState.items.length === 0) {
    body = (
      <div className="fpr-state">
        <RunStatus
          status="empty"
          text="没有符合条件的足迹"
          actions={[{ label: '清空筛选', onClick: clearFilters, testId: 'records-empty-clear' }]}
        />
      </div>
    );
  } else {
    body = (
      <FootprintWaterfall
        items={listState.items}
        loadingMore={listState.loadingMore}
        hasMore={listState.pagination?.hasMore ?? false}
        onLoadMore={loadMore}
        onEdit={(item, focus) => setEditTarget({ item, focus })}
      />
    );
  }

  return (
    <AppShell active="footprint">
      <div className="fpr-page">
        <header className="fpr-head">
          <Tooltip title="返回足迹地图">
            <Button
              type="text"
              icon={<ArrowLeftOutlined />}
              aria-label="返回足迹地图"
              onClick={() => navigate('/footprint')}
            />
          </Tooltip>
          <div className="fpr-title">
            <b>足迹记录</b>
          </div>
          <div className="fpr-head-actions">
            <Segmented
              aria-label="切换足迹视图"
              value={view}
              options={VIEW_OPTIONS}
              onChange={(value) => changeView(value as RecordsView)}
              data-testid="records-view-switch"
            />
            <Dropdown
              trigger={['click']}
              menu={{
                items: [
                  { key: 'json', label: '导出 JSON' },
                  { key: 'xlsx', label: '导出 xlsx' },
                ],
                onClick: ({ key }) => {
                  if (key === 'json' || key === 'xlsx') downloadFootprintExport(key);
                },
              }}
            >
              <Button icon={<DownloadOutlined />} data-testid="records-export">
                导出
              </Button>
            </Dropdown>
            <Button
              icon={<UploadOutlined />}
              onClick={() => setImportOpen(true)}
              data-testid="records-import"
            >
              导入
            </Button>
            <Button icon={<ShareAltOutlined />} onClick={share} data-testid="records-share">
              分享
            </Button>
            <Button
              icon={<ClearOutlined />}
              disabled={!hasFilters}
              onClick={clearFilters}
              data-testid="records-clear-filters"
            >
              清空筛选
            </Button>
          </div>
        </header>

        <FootprintFilters values={filters} years={years ?? []} onChange={applyFilters} />

        {body}

        <ImportDialog
          open={importOpen}
          onClose={() => setImportOpen(false)}
          onImported={handleImported}
        />

        <FootprintFormModal
          open={editTarget !== null}
          mode="edit"
          footprint={editTarget?.item ?? null}
          initialFocus={editTarget?.focus}
          onClose={() => setEditTarget(null)}
          onSaved={handleEdited}
        />
      </div>
    </AppShell>
  );
}
