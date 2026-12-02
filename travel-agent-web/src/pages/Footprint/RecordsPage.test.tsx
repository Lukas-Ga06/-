// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App } from 'antd';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import RecordsPage from './RecordsPage';
import { MAX_IMPORT_BYTES } from './ImportDialog';
import { footprintExportUrl } from '../../api/footprint';
import type { Footprint, FootprintYearCount, ImportReport } from '../../types/footprint';

const api = vi.hoisted(() => ({
  listFootprints: vi.fn(),
  listFootprintYears: vi.fn(),
  listFootprintPhotos: vi.fn(),
  listTags: vi.fn(),
  importFootprints: vi.fn(),
  createFootprint: vi.fn(),
  updateFootprint: vi.fn(),
}));

vi.mock('../../api/footprint', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/footprint')>();
  return {
    ...actual,
    listFootprints: api.listFootprints,
    listFootprintYears: api.listFootprintYears,
    listFootprintPhotos: api.listFootprintPhotos,
    listTags: api.listTags,
    importFootprints: api.importFootprints,
    createFootprint: api.createFootprint,
    updateFootprint: api.updateFootprint,
    footprintPhotoSrc: (photo: { url: string }, ticket: string | null) =>
      ticket ? `${photo.url}?ticket=${ticket}` : photo.url,
  };
});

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

function importReport(patch: Partial<ImportReport> = {}): ImportReport {
  return {
    mode: 'dryrun',
    dryRun: true,
    total: 2,
    created: 1,
    updated: 0,
    skipped: 1,
    errors: [],
    ...patch,
  };
}

function importFileInput(): HTMLInputElement {
  const input = document.querySelector<HTMLInputElement>('.ant-modal input[type="file"]');
  if (!input) throw new Error('导入弹窗里没有文件输入框');
  return input;
}

async function openImportDialog(): Promise<HTMLElement> {
  fireEvent.click(screen.getByTestId('records-import'));
  return await screen.findByRole('dialog');
}

function pickImportFile(name = 'footprints.json', content = '{"formatVersion":1}'): File {
  const file = new File([content], name, { type: 'application/json' });
  fireEvent.change(importFileInput(), { target: { files: [file] } });
  return file;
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

describe('RecordsPage · 编辑补录', () => {
  it('瀑布流卡片可编辑：弹窗预填，保存以 PUT 提交全部可编辑字段并刷新三条链路', async () => {
    renderPage();
    await screen.findByTestId('records-card');

    fireEvent.click(screen.getByRole('button', { name: '编辑 西湖' }));
    expect(await screen.findByTestId('footprint-form-modal')).toBeTruthy();
    expect((screen.getByPlaceholderText('例如 西湖') as HTMLInputElement).value).toBe('西湖');
    expect((screen.getByPlaceholderText('例如 杭州') as HTMLInputElement).value).toBe('杭州');

    fireEvent.click(screen.getByTestId('footprint-form-submit'));

    await waitFor(() =>
      expect(api.updateFootprint).toHaveBeenCalledWith(
        1,
        expect.objectContaining({
          placeName: '西湖',
          cityName: '杭州',
          province: '浙江省',
          district: '',
          visitedAt: '2025-05-01T09:00:00',
          stayDays: 3,
          companions: 0,
          transportMode: 'train',
          perCapitaCost: 100,
          tags: [],
        }),
      ),
    );
    expect(await screen.findByText('已更新足迹')).toBeTruthy();
    await waitFor(() => expect(api.listFootprints).toHaveBeenCalledTimes(2));
    expect(api.listFootprintYears).toHaveBeenCalledTimes(2);
  });

  it('「待补省份」入口是可键盘触达的按钮，打开弹窗后聚焦省份选择框', async () => {
    api.listFootprints.mockResolvedValue(page([footprint({ province: null })]));
    renderPage();
    await screen.findByTestId('records-card');

    fireEvent.click(screen.getByRole('button', { name: '补录 西湖 的省份' }));

    expect(await screen.findByTestId('footprint-form-modal')).toBeTruthy();
    const province = screen.getByTestId('footprint-form-province');
    await waitFor(() => expect(province.contains(document.activeElement)).toBe(true));
  });

  it('保存失败展示后端 message，且不触发刷新', async () => {
    api.updateFootprint.mockRejectedValue(new Error('省份必须是 34 个省级行政区全称之一'));
    renderPage();
    await screen.findByTestId('records-card');

    fireEvent.click(screen.getByRole('button', { name: '编辑 西湖' }));
    fireEvent.click(await screen.findByTestId('footprint-form-submit'));

    expect(await screen.findByText('省份必须是 34 个省级行政区全称之一')).toBeTruthy();
    expect(api.listFootprints).toHaveBeenCalledTimes(1);
  });
});

describe('RecordsPage · 导入导出', () => {
  it('工具栏一层可达：导出 JSON / 导出 xlsx / 导入，导出是同源直链下载', async () => {
    renderPage();
    await screen.findByTestId('records-card');

    expect(footprintExportUrl('json')).toBe('/api/footprints/export?format=json');
    expect(footprintExportUrl('xlsx')).toBe('/api/footprints/export?format=xlsx');

    const anchorClick = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    try {
      fireEvent.click(screen.getByTestId('records-export'));
      expect(await screen.findByText('导出 JSON')).toBeTruthy();
      expect(screen.getByText('导出 xlsx')).toBeTruthy();

      fireEvent.click(screen.getByText('导出 JSON'));
      expect(anchorClick).toHaveBeenCalledTimes(1);
      const anchor = anchorClick.mock.instances[0] as HTMLAnchorElement;
      expect(anchor.getAttribute('href')).toBe('/api/footprints/export?format=json');
      expect(anchor.hasAttribute('download')).toBe(true);
    } finally {
      anchorClick.mockRestore();
    }

    expect(screen.getByTestId('records-import')).toBeTruthy();
  });

  it('默认 dryrun 提交：FormData 带 file、mode=dryrun，展示计数、逐行错误与「预览，未写入」', async () => {
    api.importFootprints.mockResolvedValue(
      importReport({
        dryRun: true,
        total: 3,
        created: 1,
        updated: 0,
        skipped: 1,
        errors: [
          { row: 2, message: '到访时间不能为空' },
          { row: 4, message: '行程不属于当前账号' },
        ],
      }),
    );

    renderPage();
    await screen.findByTestId('records-card');
    await openImportDialog();

    expect(screen.getByText('仅预览（不写库）')).toBeTruthy();
    expect(screen.getByText('跳过重复')).toBeTruthy();
    expect(screen.getByText('覆盖重复（整体成功或整体回滚）')).toBeTruthy();

    const file = pickImportFile();
    const submit = screen.getByRole('button', { name: '开始预览' });
    await waitFor(() => expect(submit.hasAttribute('disabled')).toBe(false));
    fireEvent.click(submit);

    await waitFor(() => expect(api.importFootprints).toHaveBeenCalledWith(file, 'dryrun'));
    expect(await screen.findByTestId('import-report')).toBeTruthy();
    expect(screen.getByTestId('import-report-total').textContent).toBe('3');
    expect(screen.getByTestId('import-report-created').textContent).toBe('1');
    expect(screen.getByTestId('import-report-updated').textContent).toBe('0');
    expect(screen.getByTestId('import-report-skipped').textContent).toBe('1');
    expect(screen.getByTestId('import-dryrun-notice').textContent).toContain('预览，未写入');
    expect(screen.getByText('第 2 行')).toBeTruthy();
    expect(screen.getByText('到访时间不能为空')).toBeTruthy();
    expect(screen.getByText('第 4 行')).toBeTruthy();

    // dryrun 没有写库：列表与年份统计都不重拉
    expect(api.listFootprints).toHaveBeenCalledTimes(1);
    expect(api.listFootprintYears).toHaveBeenCalledTimes(1);
  });

  it('overwrite 成功：展示 updated 计数，并保留筛选刷新列表与年份统计', async () => {
    api.importFootprints.mockResolvedValue(
      importReport({
        mode: 'overwrite',
        dryRun: false,
        total: 2,
        created: 0,
        updated: 2,
        skipped: 0,
      }),
    );

    renderPage('/footprint/records?keyword=%E8%A5%BF%E6%B9%96');
    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenCalledWith(
        expect.objectContaining({ keyword: '西湖', limit: 20, offset: 0 }),
      ),
    );
    await openImportDialog();

    const file = pickImportFile();
    fireEvent.click(screen.getByRole('radio', { name: /覆盖重复/ }));
    fireEvent.click(screen.getByRole('button', { name: '开始导入' }));

    await waitFor(() => expect(api.importFootprints).toHaveBeenCalledWith(file, 'overwrite'));
    expect((await screen.findByTestId('import-report-updated')).textContent).toBe('2');
    expect(screen.queryByTestId('import-dryrun-notice')).toBeNull();

    await waitFor(() => expect(api.listFootprints).toHaveBeenCalledTimes(2));
    expect(api.listFootprints).toHaveBeenLastCalledWith(
      expect.objectContaining({ keyword: '西湖', limit: 20, offset: 0 }),
    );
    expect(api.listFootprintYears).toHaveBeenCalledTimes(2);
    expect(decodedSearch()).toContain('keyword=西湖');
  });

  it('时间线视图下非 dryrun 导入成功后重新请求该年数据（按年缓存失效）', async () => {
    vi.stubGlobal('IntersectionObserver', undefined);
    api.listFootprints.mockImplementation((query: { year?: number }) =>
      Promise.resolve(page([footprint({ placeName: `year-${query.year}` })])),
    );
    api.importFootprints.mockResolvedValue(
      importReport({ mode: 'skip', dryRun: false, total: 2, created: 0, updated: 0, skipped: 2 }),
    );

    renderPage('/footprint/records?view=timeline&year=2025');
    expect(await screen.findByTestId('timeline-year-2025')).toBeTruthy();
    await waitFor(() =>
      expect(api.listFootprints).toHaveBeenCalledWith(
        expect.objectContaining({ year: 2025, limit: 200 }),
      ),
    );
    const yearCalls = () =>
      api.listFootprints.mock.calls.filter(([query]) => query.year === 2025).length;
    expect(yearCalls()).toBe(1);

    await openImportDialog();
    pickImportFile();
    fireEvent.click(screen.getByRole('radio', { name: '跳过重复' }));
    fireEvent.click(screen.getByRole('button', { name: '开始导入' }));

    await waitFor(() => expect(api.listFootprintYears).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(yearCalls()).toBe(2));
  });

  it('400 展示后端 message（含行号与 overwrite 整体回滚说明），且不触发刷新', async () => {
    api.importFootprints.mockRejectedValue(
      Object.assign(new Error('第 3 行：到访时间不能为空；overwrite 已整体回滚，未写入任何数据'), {
        status: 400,
      }),
    );

    renderPage();
    await screen.findByTestId('records-card');
    await openImportDialog();
    pickImportFile();
    fireEvent.click(screen.getByRole('radio', { name: /覆盖重复/ }));
    fireEvent.click(screen.getByRole('button', { name: '开始导入' }));

    expect(await screen.findByTestId('import-error')).toBeTruthy();
    expect(
      screen.getByText('第 3 行：到访时间不能为空；overwrite 已整体回滚，未写入任何数据'),
    ).toBeTruthy();
    expect(api.listFootprints).toHaveBeenCalledTimes(1);
    expect(api.listFootprintYears).toHaveBeenCalledTimes(1);
  });

  it('403 展示账号不符文案，不静默吞错', async () => {
    api.importFootprints.mockRejectedValue(
      Object.assign(new Error('导出文件属于其他账号，不能导入当前账号'), { status: 403 }),
    );

    renderPage();
    await screen.findByTestId('records-card');
    await openImportDialog();
    pickImportFile();
    fireEvent.click(screen.getByRole('button', { name: '开始预览' }));

    expect(await screen.findByText('文件属于其他账号，不能导入当前账号。')).toBeTruthy();
  });

  it('文件类型与大小在 UI 侧先拦：非法文件不发起导入', async () => {
    renderPage();
    await screen.findByTestId('records-card');
    await openImportDialog();

    fireEvent.change(importFileInput(), {
      target: { files: [new File(['x'], 'notes.txt', { type: 'text/plain' })] },
    });
    expect(await screen.findByText('仅支持 .json 或 .xlsx 文件')).toBeTruthy();
    expect(screen.getByRole('button', { name: '开始预览' }).hasAttribute('disabled')).toBe(true);

    pickImportFile('ok.json');
    await waitFor(() =>
      expect(screen.getByRole('button', { name: '开始预览' }).hasAttribute('disabled')).toBe(false),
    );

    fireEvent.change(importFileInput(), {
      target: {
        files: [new File([new Uint8Array(MAX_IMPORT_BYTES + 1)], 'huge.json')],
      },
    });
    expect(await screen.findByText('文件不能超过 10MB')).toBeTruthy();
    expect(screen.getByRole('button', { name: '开始预览' }).hasAttribute('disabled')).toBe(true);
    expect(api.importFootprints).not.toHaveBeenCalled();
  });
});
