// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App } from 'antd';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import RecordsPage from './RecordsPage';
import type { Footprint, FootprintYearCount } from '../../types/footprint';

const api = vi.hoisted(() => ({
  listFootprints: vi.fn(),
  listFootprintYears: vi.fn(),
  listFootprintPhotos: vi.fn(),
  listTags: vi.fn(),
}));

vi.mock('../../api/footprint', () => ({
  listFootprints: api.listFootprints,
  listFootprintYears: api.listFootprintYears,
  listFootprintPhotos: api.listFootprintPhotos,
  listTags: api.listTags,
  footprintPhotoSrc: (photo: { url: string }, ticket: string | null) =>
    ticket ? `${photo.url}?ticket=${ticket}` : photo.url,
}));

vi.mock('../../api/ticket', () => ({ useAccessTicket: () => 'media-ticket' }));

// 外壳侧栏不是本用例的被测对象（它自己会拉备忘计数）
vi.mock('../../components/AppShell', () => ({
  default: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
}));

const YEARS: FootprintYearCount[] = [
  { year: 2025, count: 2 },
  { year: 2024, count: 1 },
];

function footprint(patch: Partial<Footprint> = {}): Footprint {
  return {
    id: 1,
    placeName: '西湖',
    cityName: '杭州',
    province: '浙江省',
    visitedAt: '2025-05-01T09:00:00',
    transportMode: 'train',
    stayDays: 3,
    companions: 0,
    perCapitaCost: 100,
    ...patch,
  };
}

function page(items: Footprint[], hasMore = false, total = items.length) {
  return { items, pagination: { total, limit: 20, offset: 0, hasMore } };
}

/** 记录当前路由：筛选是否写回 URL、路径有没有被改动都看这里 */
function LocationProbe() {
  const location = useLocation();
  return (
    <>
      <span data-testid="location-search">{location.search}</span>
      <span data-testid="location-path">{location.pathname}</span>
    </>
  );
}

function renderPage(entry = '/footprint/records') {
  return render(
    <MemoryRouter initialEntries={[entry]}>
      <App>
        <Routes>
          <Route path="/footprint/records" element={<RecordsPage />} />
          <Route path="/footprint" element={<div data-testid="footprint-page" />} />
        </Routes>
        <LocationProbe />
      </App>
    </MemoryRouter>,
  );
}

function searchText(): string {
  return screen.getByTestId('location-search').textContent ?? '';
}

function decodedSearch(): string {
  return decodeURIComponent(searchText());
}

function filtersBar(): HTMLElement {
  return screen.getByTestId('records-filters');
}

function keywordInput(): HTMLInputElement {
  return screen.getByPlaceholderText('搜地点 / 城市 / 备注') as HTMLInputElement;
}

/** 关键词输入框有 300ms 防抖：推进定时器后再断言 URL */
async function typeKeyword(value: string): Promise<void> {
  vi.useFakeTimers();
  try {
    fireEvent.change(keywordInput(), { target: { value } });
    await act(async () => {
      vi.advanceTimersByTime(300);
    });
  } finally {
    vi.useRealTimers();
  }
}

beforeEach(() => {
  api.listFootprintYears.mockResolvedValue(YEARS);
  api.listFootprints.mockResolvedValue(page([footprint()]));
  api.listFootprintPhotos.mockResolvedValue([]);
  api.listTags.mockResolvedValue([]);
});

afterEach(() => {
  cleanup();
  Object.values(api).forEach((mock) => mock.mockReset());
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('RecordsPage · URL 直开还原', () => {
  it('从分享链接直开时按 URL 还原筛选与筛选栏显示值', async () => {
    api.listFootprintYears.mockResolvedValue([{ year: 2025, count: 2 }]);

    renderPage(
      '/footprint/records?province=%E6%B5%99%E6%B1%9F%E7%9C%81&year=2025&keyword=%E8%A5%BF%E6%B9%96',
    );

    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenCalledWith(
        expect.objectContaining({
          province: '浙江省',
          year: 2025,
          keyword: '西湖',
          limit: 20,
          offset: 0,
        }),
      ),
    );
    expect(api.listFootprintYears).toHaveBeenCalledTimes(1);

    const bar = filtersBar();
    expect(
      (within(bar).getByPlaceholderText('搜地点 / 城市 / 备注') as HTMLInputElement).value,
    ).toBe('西湖');
    // 年份下拉的选项标签要等 /footprints/years 落地后才有（此前 Select 只显示原始值 2025）
    expect(await within(bar).findByText('2025 年（2 条）')).toBeTruthy();
    expect(within(bar).getByText('浙江省')).toBeTruthy();

    expect(await screen.findByTestId('records-card')).toBeTruthy();
  });

  it('非法 year 值整键忽略，列表按无年份筛选请求', async () => {
    renderPage('/footprint/records?year=abc');

    await waitFor(() => expect(api.listFootprints).toHaveBeenCalledWith({ limit: 20, offset: 0 }));
    expect(within(filtersBar()).getByText('全部年份')).toBeTruthy();
  });

  it('分享链接里的 tag 直接参与筛选', async () => {
    renderPage('/footprint/records?tag=%E8%9C%9C%E6%9C%88');

    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenCalledWith(
        expect.objectContaining({ tag: '蜜月', limit: 20, offset: 0 }),
      ),
    );
  });
});

describe('RecordsPage · 筛选写回 URL', () => {
  it('选年份写回 URL 的 search，路径不变（replace 语义）', async () => {
    renderPage();
    await screen.findByTestId('records-card');

    const yearCombobox = screen.getByRole('combobox', { name: '按年份筛选' });
    fireEvent.mouseDown(yearCombobox);

    fireEvent.click(await screen.findByText('2025 年（2 条）'));

    await waitFor(() => expect(decodedSearch()).toContain('year=2025'));
    expect(screen.getByTestId('location-path').textContent).toBe('/footprint/records');
    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenLastCalledWith(
        expect.objectContaining({ year: 2025, limit: 20, offset: 0 }),
      ),
    );
  });

  it('关键词 300ms 防抖后写回 URL，并只改 search', async () => {
    renderPage();
    await screen.findByTestId('records-card');

    await typeKeyword('西湖');

    await waitFor(() => expect(decodedSearch()).toContain('keyword=西湖'));
    expect(screen.getByTestId('location-path').textContent).toBe('/footprint/records');
    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenLastCalledWith(
        expect.objectContaining({ keyword: '西湖', limit: 20, offset: 0 }),
      ),
    );
  });

  it('选标签写回 URL 并参与列表请求', async () => {
    api.listTags.mockResolvedValue([{ id: 1, name: '蜜月', usageCount: 2 }]);
    renderPage();
    await screen.findByTestId('records-card');

    const tagCombobox = screen.getByRole('combobox', { name: '按标签筛选' });
    fireEvent.mouseDown(tagCombobox);
    fireEvent.click(await screen.findByText('蜜月（2）'));

    await waitFor(() => expect(decodedSearch()).toContain('tag=蜜月'));
    expect(screen.getByTestId('location-path').textContent).toBe('/footprint/records');
    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenLastCalledWith(
        expect.objectContaining({ tag: '蜜月', limit: 20, offset: 0 }),
      ),
    );
  });

  it('清空筛选删掉全部筛选键，保留视图键', async () => {
    renderPage('/footprint/records?province=%E6%B5%99%E6%B1%9F%E7%9C%81&year=2025');

    await waitFor(() => expect(api.listFootprints).toHaveBeenCalled());
    fireEvent.click(screen.getByTestId('records-clear-filters'));

    await waitFor(() => expect(searchText()).toBe(''));
    expect(screen.getByTestId('records-clear-filters').hasAttribute('disabled')).toBe(true);
  });
});

describe('RecordsPage · 筛选与分页', () => {
  it('加载更多用 offset=items.length 追加；改筛选后回到 offset 0 且列表重置', async () => {
    const firstPage = Array.from({ length: 20 }, (_, index) =>
      footprint({ id: index + 1, placeName: `地点 ${index + 1}` }),
    );
    const secondPage = [footprint({ id: 21, placeName: '补充分页的地点' })];
    api.listFootprints.mockResolvedValueOnce(page(firstPage, true, 21)).mockResolvedValueOnce({
      items: secondPage,
      pagination: { total: 21, limit: 20, offset: 20, hasMore: false },
    });

    renderPage();

    expect(await screen.findByText('地点 1')).toBeTruthy();
    fireEvent.click(screen.getByTestId('records-load-more'));

    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenLastCalledWith(
        expect.objectContaining({ limit: 20, offset: 20 }),
      ),
    );
    expect(await screen.findByText('补充分页的地点')).toBeTruthy();
    // 第二页落地后没有更多：按钮换成完成文案
    expect(screen.getByText('已全部加载')).toBeTruthy();

    api.listFootprints.mockResolvedValueOnce(
      page([footprint({ id: 99, placeName: '筛选命中的地点' })]),
    );
    await typeKeyword('杭州');

    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenLastCalledWith(
        expect.objectContaining({ keyword: '杭州', limit: 20, offset: 0 }),
      ),
    );
    expect(await screen.findByText('筛选命中的地点')).toBeTruthy();
    await waitFor(() => expect(screen.queryByText('地点 1')).toBeNull());
    expect(screen.queryByText('补充分页的地点')).toBeNull();
  });
});

describe('RecordsPage · 空态与失败态', () => {
  it('没有符合条件的足迹给空态，并可一键清空筛选重拉', async () => {
    api.listFootprints.mockResolvedValue({ items: [], pagination: null });
    renderPage('/footprint/records?province=%E6%B5%99%E6%B1%9F%E7%9C%81');

    expect(await screen.findByText('没有符合条件的足迹')).toBeTruthy();

    fireEvent.click(screen.getByTestId('records-empty-clear'));

    await waitFor(() => expect(searchText()).toBe(''));
    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenLastCalledWith({ limit: 20, offset: 0 }),
    );
  });

  it('列表请求失败显示错误与重试，重试后恢复并清掉错误', async () => {
    api.listFootprints.mockRejectedValueOnce(new Error('足迹接口炸了'));
    api.listFootprints.mockResolvedValueOnce(page([footprint({ placeName: '重试后的地点' })]));

    renderPage();

    expect(await screen.findByText('足迹接口炸了')).toBeTruthy();
    expect(screen.queryByText('没有符合条件的足迹')).toBeNull();

    fireEvent.click(screen.getByTestId('records-list-retry'));

    expect(await screen.findByText('重试后的地点')).toBeTruthy();
    expect(screen.queryByText('足迹接口炸了')).toBeNull();
    expect(api.listFootprints).toHaveBeenCalledTimes(2);
  });

  it('年份接口失败显示 failed 与重试，恢复后正常出列表', async () => {
    api.listFootprintYears.mockRejectedValueOnce(new Error('年份接口炸了'));
    api.listFootprintYears.mockResolvedValueOnce(YEARS);

    renderPage();

    expect(await screen.findByText('年份接口炸了')).toBeTruthy();
    expect(screen.queryByTestId('records-card')).toBeNull();

    fireEvent.click(screen.getByTestId('records-years-retry'));

    expect(await screen.findByTestId('records-card')).toBeTruthy();
    expect(screen.queryByText('年份接口炸了')).toBeNull();
    expect(screen.queryByTestId('records-years-retry')).toBeNull();

    // 年份数据确实重新拉回来了：打开年份下拉能看到恢复后的选项
    fireEvent.mouseDown(screen.getByRole('combobox', { name: '按年份筛选' }));
    expect(await screen.findByText('2025 年（2 条）')).toBeTruthy();
  });
});

describe('RecordsPage · 分享', () => {
  it('分享按钮复制当前筛选链接，成功给出提示', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText },
      configurable: true,
    });

    renderPage('/footprint/records?province=%E6%B5%99%E6%B1%9F%E7%9C%81&year=2025');
    await waitFor(() => expect(api.listFootprints).toHaveBeenCalled());

    fireEvent.click(screen.getByTestId('records-share'));

    await waitFor(() => expect(writeText).toHaveBeenCalledTimes(1));
    const link = String(writeText.mock.calls[0][0]);
    const decoded = decodeURIComponent(link);
    expect(decoded).toContain('province=浙江省');
    expect(decoded).toContain('year=2025');
    expect(await screen.findByText('链接已复制')).toBeTruthy();

    Reflect.deleteProperty(navigator, 'clipboard');
  });

  it('剪贴板不可用时提示手动复制', async () => {
    Object.defineProperty(navigator, 'clipboard', { value: undefined, configurable: true });

    renderPage();
    await waitFor(() => expect(api.listFootprints).toHaveBeenCalled());

    fireEvent.click(screen.getByTestId('records-share'));

    expect(await screen.findByText('复制失败，请手动复制地址栏链接')).toBeTruthy();
    Reflect.deleteProperty(navigator, 'clipboard');
  });
});

describe('RecordsPage · 时间线视图', () => {
  it('URL 直开时间线：年份分节渲染，年份数据按 limit 200 请求', async () => {
    // happy-dom 自带的 IntersectionObserver 永不触发；置空后时间线按「全部年份可见」上报
    vi.stubGlobal('IntersectionObserver', undefined);

    renderPage('/footprint/records?view=timeline');

    expect(searchText()).toContain('view=timeline');
    expect(await screen.findByTestId('timeline-year-2025')).toBeTruthy();
    expect(screen.getByTestId('timeline-year-2024')).toBeTruthy();
    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenCalledWith(
        expect.objectContaining({ year: 2025, limit: 200 }),
      ),
    );
    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenCalledWith(
        expect.objectContaining({ year: 2024, limit: 200 }),
      ),
    );
    expect(api.listFootprintYears).toHaveBeenCalledTimes(1);
    expect(api.listFootprints).not.toHaveBeenCalledWith(expect.objectContaining({ offset: 0 }));
  });

  it('时间线只展示 URL 指定年份的分节，其余年份不请求', async () => {
    vi.stubGlobal('IntersectionObserver', undefined);

    renderPage('/footprint/records?view=timeline&year=2025');

    expect(await screen.findByTestId('timeline-year-2025')).toBeTruthy();
    expect(screen.queryByTestId('timeline-year-2024')).toBeNull();
    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenCalledWith(
        expect.objectContaining({ year: 2025, limit: 200 }),
      ),
    );
    expect(api.listFootprints).toHaveBeenCalledTimes(1);
  });

  it('切换视图写 URL：时间线写入 view=timeline，回到瀑布流删除该键', async () => {
    vi.stubGlobal('IntersectionObserver', undefined);

    renderPage();
    await screen.findByTestId('records-card');

    fireEvent.click(screen.getByRole('radio', { name: '时间线' }));
    await waitFor(() => expect(searchText()).toContain('view=timeline'));
    expect(await screen.findByTestId('timeline-year-2025')).toBeTruthy();

    fireEvent.click(screen.getByRole('radio', { name: '瀑布流' }));
    await waitFor(() => expect(searchText()).toBe(''));
    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenLastCalledWith(
        expect.objectContaining({ limit: 20, offset: 0 }),
      ),
    );
  });

  it('单年超出 200 条时按分页 total 提示截断，总数等于条数时不提示', async () => {
    vi.stubGlobal('IntersectionObserver', undefined);
    const many = Array.from({ length: 200 }, (_, index) =>
      footprint({ id: 1000 + index, visitedAt: '2025-05-01T09:00:00' }),
    );
    api.listFootprints.mockImplementation((query: { year?: number }) =>
      Promise.resolve(query.year === 2025 ? page(many, true, 240) : page([])),
    );

    renderPage('/footprint/records?view=timeline');

    const hint = await screen.findByTestId('timeline-truncated-2025');
    expect(hint.textContent).toBe('该年共 240 条，仅显示最近 200 条');
    // 2024 年 total = 0（空数组）：不提示，也不把空年份说成被截断
    expect(screen.queryByTestId('timeline-truncated-2024')).toBeNull();
  });

  it('年份加载失败时不渲染时间线分节，只给失败态', async () => {
    api.listFootprintYears.mockRejectedValue(new Error('年份接口炸了'));

    renderPage('/footprint/records?view=timeline');

    expect(await screen.findByText('年份接口炸了')).toBeTruthy();
    expect(screen.queryByTestId('timeline-year-2025')).toBeNull();
  });
});
