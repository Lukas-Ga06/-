// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import FootprintTimeline from './FootprintTimeline';
import type { Footprint, FootprintYearCount } from '../../types/footprint';

function footprint(patch: Partial<Footprint> = {}): Footprint {
  return {
    id: 1,
    placeName: '西湖',
    visitedAt: '2025-05-01T09:00:00',
    ...patch,
  };
}

const YEARS: FootprintYearCount[] = [
  { year: 2026, count: 0 },
  { year: 2025, count: 2 },
  { year: 2024, count: 3 },
];

const ITEMS: Record<number, Footprint[]> = {
  2025: [
    footprint({
      id: 1,
      placeName: '西湖',
      cityName: '杭州',
      province: '浙江省',
      visitedAt: '2025-05-01T09:00:00',
      stayDays: 3,
      companions: 0,
      perCapitaCost: 100,
      transportMode: 'train',
    }),
    footprint({
      id: 2,
      placeName: '外滩',
      cityName: '上海',
      province: '上海市',
      visitedAt: '2025-10-02T18:00:00',
      stayDays: null,
      companions: 2,
      perCapitaCost: null,
      transportMode: 'flight',
    }),
  ],
};

function renderTimeline(overrides: Partial<React.ComponentProps<typeof FootprintTimeline>> = {}) {
  const onYearVisible = vi.fn();
  const result = render(
    <FootprintTimeline
      years={YEARS}
      itemsByYear={ITEMS}
      onYearVisible={onYearVisible}
      {...overrides}
    />,
  );
  return { ...result, onYearVisible };
}

/** 小结卡按 dt/dd 成对渲染，取某一项的值文本 */
function summaryValue(summary: HTMLElement, label: string): string {
  const term = Array.from(summary.querySelectorAll('dt')).find((el) => el.textContent === label);
  return term?.nextElementSibling?.textContent ?? '';
}

type IntersectionCallback = (entries: IntersectionObserverEntry[]) => void;

/** happy-dom 自带的 IntersectionObserver 是永不触发的空实现，这里按需接管回调 */
class MockIntersectionObserver {
  static instances: MockIntersectionObserver[] = [];

  readonly observed: Element[] = [];
  readonly options: IntersectionObserverInit | undefined;
  private readonly callback: IntersectionCallback;
  disconnect = vi.fn();

  constructor(callback: IntersectionCallback, options?: IntersectionObserverInit) {
    this.callback = callback;
    this.options = options;
    MockIntersectionObserver.instances.push(this);
  }

  observe(element: Element) {
    this.observed.push(element);
  }

  unobserve() {}

  takeRecords(): IntersectionObserverEntry[] {
    return [];
  }

  trigger(element: Element) {
    this.callback([{ isIntersecting: true, target: element } as IntersectionObserverEntry]);
  }
}

afterEach(() => {
  cleanup();
  MockIntersectionObserver.instances = [];
  vi.unstubAllGlobals();
});

describe('FootprintTimeline · 年度分节', () => {
  it('年份倒序分节，已加载年份渲染锚点、小结与记录行', () => {
    renderTimeline();

    const sectionIds = screen.getAllByTestId(/^timeline-year-\d{4}$/).map((section) => section.id);
    expect(sectionIds).toEqual(['year-2026', 'year-2025', 'year-2024']);

    const section = screen.getByTestId('timeline-year-2025');
    expect(section.id).toBe('year-2025');
    expect(document.getElementById('year-2025')).toBe(section);
    expect(screen.getByRole('heading', { name: /2025 年/ })).toBeTruthy();

    const summary = screen.getByTestId('timeline-summary-2025');
    expect(summaryValue(summary, '足迹')).toBe('2 条');
    expect(summaryValue(summary, '城市')).toBe('2 个');
    expect(summaryValue(summary, '省份')).toBe('2 个');
    expect(summaryValue(summary, '停留合计')).toContain('3 天');
    expect(summaryValue(summary, '花费合计')).toContain('¥100');
    expect(summaryValue(summary, '花费合计')).toContain('估算');
    // 缺失数据各自单列一行：合计只累加已填写值，缺失条数不能被静默跳过
    expect(summary.textContent).toContain('含 1 条未填停留天数');
    expect(summary.textContent).toContain('含 1 条无花费数据');
    expect(summary.textContent).not.toContain('实际花费');

    const records = screen.getAllByTestId('timeline-record');
    expect(records).toHaveLength(2);
    expect(records[0].textContent).toContain('05-01');
    expect(records[0].textContent).toContain('西湖');
    expect(records[0].textContent).toContain('杭州');
    expect(records[0].textContent).toContain('火车');
    expect(records[0].textContent).toContain('独自');
    expect(records[0].textContent).toContain('¥100/人');
    expect(records[1].textContent).toContain('10-02');
    expect(records[1].textContent).toContain('外滩');
    expect(records[1].textContent).toContain('同行 2 人');
    expect(records[1].textContent).toContain('飞机');
    expect(records[1].textContent).toContain('未记花费');
  });

  it('未知交通方式原样展示，同行与交通方式未填时不渲染', () => {
    renderTimeline({
      itemsByYear: {
        2025: [
          footprint({ id: 7, placeName: '鼓浪屿', transportMode: 'rocket' }),
          footprint({ id: 8, placeName: '曾厝垵', transportMode: null, companions: null }),
        ],
      },
    });

    expect(screen.getByText('rocket')).toBeTruthy();

    const records = screen.getAllByTestId('timeline-record');
    expect(records[1].querySelector('.fpt-record-transport')).toBeNull();
    expect(records[1].textContent).not.toContain('同行');
    expect(records[1].textContent).not.toContain('独自');
    expect(records[1].textContent).toContain('未记花费');
  });

  it('加载中、未加载与已加载为空的年份各有对应状态', () => {
    renderTimeline({ loadingYears: [2024] });

    const loading = screen.getByTestId('timeline-year-2024-status');
    expect(loading.getAttribute('data-status')).toBe('loading');
    expect(loading.textContent).toContain('正在加载 2024 年足迹…');

    const placeholder = screen.getByTestId('timeline-year-2026-placeholder');
    expect(placeholder.textContent).toBe('滚动到此处加载');
    expect(screen.queryByTestId('timeline-year-2026-status')).toBeNull();

    cleanup();
    renderTimeline({ itemsByYear: { 2025: ITEMS[2025], 2026: [] } });

    const empty = screen.getByTestId('timeline-year-2026-status');
    expect(empty.getAttribute('data-status')).toBe('empty');
    expect(empty.textContent).toContain('2026 年没有符合条件的足迹');
    expect(screen.queryByTestId('timeline-summary-2026')).toBeNull();
  });

  it('完全没有年份时显示空态，不渲染导航', () => {
    renderTimeline({ years: [], itemsByYear: {} });

    expect(screen.getByText('还没有足迹')).toBeTruthy();
    expect(document.querySelector('[data-status="empty"]')).not.toBeNull();
    expect(screen.queryByTestId('timeline-nav-2025')).toBeNull();
  });

  it('点年份导航滚动到对应年份锚点', () => {
    renderTimeline();

    const section = screen.getByTestId('timeline-year-2025');
    const scrollSpy = vi.fn<(options?: boolean | ScrollIntoViewOptions) => void>();
    section.scrollIntoView = scrollSpy;

    fireEvent.click(screen.getByTestId('timeline-nav-2025'));

    expect(scrollSpy).toHaveBeenCalledTimes(1);
    expect(scrollSpy).toHaveBeenCalledWith({ behavior: 'smooth', block: 'start' });
    expect(section.id).toBe('year-2025');
  });
});

describe('FootprintTimeline · 编辑入口', () => {
  it('提供 onEdit 时每条记录都有编辑按钮，点击回传该条足迹', () => {
    const onEdit = vi.fn();
    renderTimeline({ onEdit });

    const buttons = screen.getAllByRole('button', { name: /^编辑 / });
    expect(buttons).toHaveLength(2);

    fireEvent.click(buttons[1]);

    expect(onEdit).toHaveBeenCalledTimes(1);
    expect(onEdit).toHaveBeenCalledWith(expect.objectContaining({ id: 2, placeName: '外滩' }));
  });

  it('没有 onEdit 时不渲染编辑按钮', () => {
    renderTimeline();

    expect(screen.queryByRole('button', { name: /^编辑 / })).toBeNull();
  });
});

describe('FootprintTimeline · 单年上限截断提示', () => {
  it('分页总数大于已加载条数时提示只显示了最近一页', () => {
    renderTimeline({ totalsByYear: { 2025: 240 } });

    const hint = screen.getByTestId('timeline-truncated-2025');
    expect(hint.textContent).toBe('该年共 240 条，仅显示最近 2 条');
    // 未加载的年份没有条目也没有总数：既不出提示，也不出错误的条数
    expect(screen.queryByTestId('timeline-truncated-2024')).toBeNull();
    expect(screen.queryByTestId('timeline-truncated-2026')).toBeNull();
  });

  it('总数等于已加载条数、或后端没给分页元数据时不提示', () => {
    renderTimeline({ totalsByYear: { 2025: 2 } });
    expect(screen.queryByTestId('timeline-truncated-2025')).toBeNull();

    cleanup();
    renderTimeline();
    expect(screen.queryByTestId('timeline-truncated-2025')).toBeNull();
  });
});

describe('FootprintTimeline · 视口上报与导航高亮', () => {
  it('年份首次相交上报一次并点亮导航，重复相交不重复上报', () => {
    vi.stubGlobal('IntersectionObserver', MockIntersectionObserver);
    const onYearVisible = vi.fn();
    const { unmount } = render(
      <FootprintTimeline years={YEARS} itemsByYear={ITEMS} onYearVisible={onYearVisible} />,
    );

    const observer = MockIntersectionObserver.instances[0];
    expect(observer.options?.rootMargin).toBe('160px 0px');
    expect(observer.observed.map((element) => element.id)).toEqual([
      'year-2026',
      'year-2025',
      'year-2024',
    ]);

    const section2025 = screen.getByTestId('timeline-year-2025');
    act(() => observer.trigger(section2025));

    expect(onYearVisible).toHaveBeenCalledTimes(1);
    expect(onYearVisible).toHaveBeenCalledWith(2025);
    expect(screen.getByTestId('timeline-nav-2025').getAttribute('aria-current')).toBe('true');
    expect(screen.getByTestId('timeline-nav-2026').getAttribute('aria-current')).toBeNull();

    act(() => observer.trigger(section2025));
    expect(onYearVisible).toHaveBeenCalledTimes(1);

    unmount();
    expect(observer.disconnect).toHaveBeenCalledTimes(1);
  });

  it('没有 IntersectionObserver 时一次性上报所有年份，当前年取第一年', () => {
    vi.stubGlobal('IntersectionObserver', undefined);
    const onYearVisible = vi.fn();
    render(<FootprintTimeline years={YEARS} itemsByYear={ITEMS} onYearVisible={onYearVisible} />);

    expect(onYearVisible.mock.calls.map(([year]) => year)).toEqual([2026, 2025, 2024]);
    expect(screen.getByTestId('timeline-nav-2026').getAttribute('aria-current')).toBe('true');
  });
});
