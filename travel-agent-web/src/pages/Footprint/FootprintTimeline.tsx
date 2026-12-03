import { useEffect, useMemo, useRef, useState } from 'react';
import { Button, Tag } from 'antd';
import { EditOutlined } from '@ant-design/icons';
import dayjs from 'dayjs';
import RunStatus from '../../components/RunStatus';
import { TRANSPORT_MODES } from '../../types/footprint';
import type { Footprint, FootprintYearCount } from '../../types/footprint';
import { groupByYear } from './groupByYear';
import type { FootprintYearGroup } from './groupByYear';
import './timeline.css';

export interface FootprintTimelineProps {
  years: FootprintYearCount[];
  itemsByYear: Partial<Record<number, Footprint[]>>;
  /** 每年符合当前筛选条件的总条数（分页 total）；大于已加载条数时提示截断 */
  totalsByYear?: Partial<Record<number, number>>;
  loadingYears?: readonly number[];
  onYearVisible: (year: number) => void;
  /** 每条记录提供编辑入口；缺省时不渲染编辑按钮 */
  onEdit?: (item: Footprint) => void;
}

/** 视口外扩 160px 提前上报年份，滚动到该年附近才开始拉数据 */
const OBSERVER_ROOT_MARGIN = '160px 0px';

function transportLabel(mode: Footprint['transportMode']): string | null {
  const value = mode?.trim();
  if (!value) return null;
  return TRANSPORT_MODES.find((item) => item.value === value)?.label ?? value;
}

function companionsLabel(companions: number | null | undefined): string | null {
  if (companions == null) return null;
  return companions > 0 ? `同行 ${companions} 人` : '独自';
}

function perCapitaLabel(value: number | null | undefined): string {
  if (value == null) return '未记花费';
  return `¥${value.toLocaleString('zh-CN', { maximumFractionDigits: 2 })}/人`;
}

function moneyLabel(value: number): string {
  return `¥${value.toLocaleString('zh-CN', { maximumFractionDigits: 2 })}`;
}

function YearSummary({ group }: { group: FootprintYearGroup }) {
  return (
    <div className="fpt-summary" data-testid={`timeline-summary-${group.year}`}>
      <dl className="fpt-summary-grid">
        <div className="fpt-summary-item">
          <dt>足迹</dt>
          <dd>{group.items.length} 条</dd>
        </div>
        <div className="fpt-summary-item">
          <dt>城市</dt>
          <dd>{group.cities.length} 个</dd>
        </div>
        <div className="fpt-summary-item">
          <dt>省份</dt>
          <dd>{group.provinces.length} 个</dd>
        </div>
        <div className="fpt-summary-item">
          <dt>停留合计</dt>
          <dd>{group.stayDays} 天</dd>
        </div>
        <div className="fpt-summary-item">
          <dt>花费合计</dt>
          <dd>
            {moneyLabel(group.cost)}
            <Tag className="fpt-estimate">估算</Tag>
          </dd>
        </div>
      </dl>
      {/* 两个合计都只累加已填写值：缺失条数各自单列一行，读者不必反推合计是否完整 */}
      {group.missingStayDaysCount > 0 ? (
        <p className="fpt-summary-note" data-testid={`timeline-missing-stay-${group.year}`}>
          含 {group.missingStayDaysCount} 条未填停留天数
        </p>
      ) : null}
      {group.missingCostCount > 0 ? (
        <p className="fpt-summary-note" data-testid={`timeline-missing-cost-${group.year}`}>
          含 {group.missingCostCount} 条无花费数据
        </p>
      ) : null}
    </div>
  );
}

interface TimelineRecordProps {
  item: Footprint;
  onEdit?: (item: Footprint) => void;
}

function TimelineRecord({ item, onEdit }: TimelineRecordProps) {
  const transport = transportLabel(item.transportMode);
  const companions = companionsLabel(item.companions);
  const city = item.cityName?.trim();

  return (
    <li className="fpt-record" data-testid="timeline-record">
      <time className="fpt-record-date" dateTime={item.visitedAt}>
        {dayjs(item.visitedAt).format('MM-DD')}
      </time>
      <div className="fpt-record-main">
        <span className="fpt-record-place">{item.placeName}</span>
        {city ? <span className="fpt-record-city">{city}</span> : null}
      </div>
      <div className="fpt-record-meta">
        {transport ? <span className="fpt-record-transport">{transport}</span> : null}
        {companions ? <span>{companions}</span> : null}
        <span
          className={item.perCapitaCost == null ? 'fpt-record-cost is-missing' : 'fpt-record-cost'}
        >
          {perCapitaLabel(item.perCapitaCost)}
        </span>
        {onEdit ? (
          <Button
            type="text"
            size="small"
            className="fpt-record-edit"
            icon={<EditOutlined />}
            aria-label={`编辑 ${item.placeName}`}
            onClick={() => onEdit(item)}
          />
        ) : null}
      </div>
    </li>
  );
}

/**
 * 年度足迹时间线：年份倒序分节，导航吸顶 + 滚动高亮。
 * 年份数据由调用方按需加载：进入视口只上报一次年份，去重与请求由容器负责。
 */
export default function FootprintTimeline({
  years,
  itemsByYear,
  totalsByYear = {},
  loadingYears = [],
  onYearVisible,
  onEdit,
}: FootprintTimelineProps) {
  const [activeYear, setActiveYear] = useState<number | null>(years[0]?.year ?? null);
  const notifiedYears = useRef(new Set<number>());
  const onYearVisibleRef = useRef(onYearVisible);

  useEffect(() => {
    onYearVisibleRef.current = onYearVisible;
  }, [onYearVisible]);

  const groupsByYear = useMemo(() => {
    const groups = new Map<number, FootprintYearGroup>();
    for (const items of Object.values(itemsByYear)) {
      if (!items) continue;
      for (const group of groupByYear(items)) groups.set(group.year, group);
    }
    return groups;
  }, [itemsByYear]);

  useEffect(() => {
    if (years.length === 0) return;

    const notifyOnce = (year: number) => {
      if (notifiedYears.current.has(year)) return;
      notifiedYears.current.add(year);
      onYearVisibleRef.current(year);
    };

    const sections = new Map<Element, number>();
    for (const entry of years) {
      const element = document.getElementById(`year-${entry.year}`);
      if (element) sections.set(element, entry.year);
    }

    // 测试或旧浏览器没有 IntersectionObserver：一次性上报全部年份，不隐藏加载入口
    if (typeof IntersectionObserver === 'undefined') {
      for (const entry of years) notifyOnce(entry.year);
      return;
    }

    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (!entry.isIntersecting) continue;
          const year = sections.get(entry.target);
          if (year === undefined) continue;
          notifyOnce(year);
          setActiveYear(year);
        }
      },
      { rootMargin: OBSERVER_ROOT_MARGIN },
    );

    for (const element of sections.keys()) observer.observe(element);
    return () => observer.disconnect();
  }, [years]);

  if (years.length === 0) {
    return <RunStatus status="empty" text="还没有足迹" />;
  }

  const scrollToYear = (year: number) => {
    document.getElementById(`year-${year}`)?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  };

  return (
    <div className="fpt">
      <nav className="fpt-nav" aria-label="年份导航">
        {years.map((entry) => (
          <button
            key={entry.year}
            type="button"
            className="fpt-nav-btn"
            data-testid={`timeline-nav-${entry.year}`}
            aria-current={activeYear === entry.year ? 'true' : undefined}
            onClick={() => scrollToYear(entry.year)}
          >
            {entry.year}
          </button>
        ))}
      </nav>

      <div className="fpt-years">
        {years.map((entry) => {
          const { year } = entry;
          const items = itemsByYear[year];
          const loading = loadingYears.includes(year);
          const group = groupsByYear.get(year);
          // 单年请求有 200 条上限：total 来自分页元数据（已按当前筛选口径计算），
          // 缺元数据时（旧后端）不猜，宁可不出提示也不给出错误的条数
          const total = totalsByYear[year];
          const truncated = items !== undefined && total !== undefined && total > items.length;

          return (
            <section
              key={year}
              id={`year-${year}`}
              className="fpt-year"
              data-testid={`timeline-year-${year}`}
              aria-labelledby={`year-${year}-title`}
            >
              <h2 className="fpt-year-title" id={`year-${year}-title`}>
                {year} 年
              </h2>

              {group ? <YearSummary group={group} /> : null}

              {items ? (
                items.length > 0 ? (
                  <ul className="fpt-records">
                    {items.map((item) => (
                      <TimelineRecord key={item.id} item={item} onEdit={onEdit} />
                    ))}
                  </ul>
                ) : (
                  <RunStatus
                    status="empty"
                    size="sm"
                    text={`${year} 年没有符合条件的足迹`}
                    testId={`timeline-year-${year}-status`}
                  />
                )
              ) : loading ? (
                <RunStatus
                  status="loading"
                  size="sm"
                  text={`正在加载 ${year} 年足迹…`}
                  testId={`timeline-year-${year}-status`}
                />
              ) : (
                <p className="fpt-placeholder" data-testid={`timeline-year-${year}-placeholder`}>
                  滚动到此处加载
                </p>
              )}

              {truncated ? (
                <p className="fpt-truncated" data-testid={`timeline-truncated-${year}`}>
                  该年共 {total} 条，仅显示最近 {items.length} 条
                </p>
              ) : null}
            </section>
          );
        })}
      </div>
    </div>
  );
}
