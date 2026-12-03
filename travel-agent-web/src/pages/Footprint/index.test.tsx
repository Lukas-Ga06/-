// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import FootprintPage from './index';
import type { TripMapPoint } from '../../types/trip';

const api = vi.hoisted(() => ({
  getTripsMap: vi.fn(),
  getExpenseOverview: vi.fn(),
  listPhotos: vi.fn(),
  deletePhoto: vi.fn(),
  uploadPhoto: vi.fn(),
  listFootprints: vi.fn(),
  listDiaries: vi.fn(),
  createFootprint: vi.fn(),
  updateFootprint: vi.fn(),
  deleteFootprint: vi.fn(),
  listTags: vi.fn(),
  listFootprintPhotos: vi.fn(),
  uploadFootprintPhoto: vi.fn(),
  deleteFootprintPhoto: vi.fn(),
  createDiary: vi.fn(),
  deleteDiary: vi.fn(),
  updateDiary: vi.fn(),
  listDiaryPhotos: vi.fn(),
  uploadDiaryPhoto: vi.fn(),
  deleteDiaryPhoto: vi.fn(),
}));

vi.mock('../../api/trip', () => ({ getTripsMap: api.getTripsMap }));
vi.mock('../../api/expense', () => ({ getExpenseOverview: api.getExpenseOverview }));
vi.mock('../../api/photo', () => ({
  listPhotos: api.listPhotos,
  deletePhoto: api.deletePhoto,
  uploadPhoto: api.uploadPhoto,
  photoSrc: (photo: { url: string }, ticket: string | null) =>
    ticket ? `${photo.url}?ticket=${ticket}` : photo.url,
}));

vi.mock('../../api/footprint', () => ({
  listFootprints: api.listFootprints,
  listDiaries: api.listDiaries,
  createFootprint: api.createFootprint,
  updateFootprint: api.updateFootprint,
  deleteFootprint: api.deleteFootprint,
  listTags: api.listTags,
  listFootprintPhotos: api.listFootprintPhotos,
  uploadFootprintPhoto: api.uploadFootprintPhoto,
  deleteFootprintPhoto: api.deleteFootprintPhoto,
  createDiary: api.createDiary,
  deleteDiary: api.deleteDiary,
  updateDiary: api.updateDiary,
  listDiaryPhotos: api.listDiaryPhotos,
  uploadDiaryPhoto: api.uploadDiaryPhoto,
  deleteDiaryPhoto: api.deleteDiaryPhoto,
  footprintPhotoSrc: (photo: { url: string }, ticket: string | null) =>
    ticket ? `${photo.url}?ticket=${ticket}` : photo.url,
}));
vi.mock('../../api/ticket', () => ({ useAccessTicket: () => 'media-ticket' }));

// 壳层与 maplibre 地图都不是本用例的被测对象：只验证页面交给地图的 props 与回调
vi.mock('../../components/AppShell', () => ({
  default: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
}));
vi.mock('../../components/FootprintMap', () => ({
  default: (props: {
    mode?: 'trip' | 'city';
    focusTripId?: number | null;
    playSignal?: number;
    onSelect?: (tripId: number) => void;
    onCityClick?: (city: string) => void;
  }) => (
    <div data-testid="fp-map" data-mode={props.mode ?? 'trip'}>
      <span data-testid="fp-focus">{props.focusTripId ?? ''}</span>
      <span data-testid="fp-play">{props.playSignal ?? 0}</span>
      {props.mode === 'city' ? (
        <button
          type="button"
          data-testid="fp-city-node"
          onClick={() => props.onCityClick?.('上海')}
        >
          城市节点
        </button>
      ) : (
        <button type="button" data-testid="fp-trip-node" onClick={() => props.onSelect?.(1)}>
          行程节点
        </button>
      )}
    </div>
  ),
}));

function point(patch: Partial<TripMapPoint> = {}): TripMapPoint {
  return {
    tripId: 1,
    name: '上海两日游',
    destination: '上海',
    status: 'CONFIRMED',
    startDate: '2026-11-01',
    endDate: '2026-11-02',
    budget: 3000,
    lat: 31.23,
    lng: 121.47,
    phase: 'PAST',
    visited: true,
    ...patch,
  };
}

const SHANGHAI = point();
const HANGZHOU = point({
  tripId: 2,
  name: '杭州周末',
  destination: '杭州',
  startDate: '2026-10-01',
  endDate: '2026-10-02',
  budget: 2000,
  lat: 30.27,
  lng: 120.15,
});

function renderPage() {
  return render(
    <MemoryRouter>
      <App>
        <FootprintPage />
      </App>
    </MemoryRouter>,
  );
}

/** 抽屉标题：城市名决定打开展示的是哪一个城市的照片 */
function drawerTitle(): string {
  return document.querySelector('.ant-drawer-title')?.textContent ?? '';
}

beforeEach(() => {
  api.getTripsMap.mockResolvedValue([]);
  api.getExpenseOverview.mockResolvedValue({
    totalSpent: 120,
    monthSpent: 120,
    count: 1,
    byPaymentMethod: { 支付宝: 120 },
    byCategory: { 餐饮: 120 },
    byTrip: [{ tripId: 1, tripName: '上海两日游', total: 120 }],
    recent: [],
  });
  api.listPhotos.mockResolvedValue([]);
  api.listFootprints.mockResolvedValue({ items: [], pagination: null });
  api.listDiaries.mockResolvedValue({ items: [], pagination: null });
  api.listTags.mockResolvedValue([]);
});

afterEach(() => {
  cleanup();
  Object.values(api).forEach((fn) => fn.mockReset());
});

describe('Footprint · 足迹照片入口（按城市 / 时间线）', () => {
  it('默认按行程展示：时间线每行有「照片」「进入」，回放与定位不回归', async () => {
    api.getTripsMap.mockResolvedValue([SHANGHAI, HANGZHOU]);

    renderPage();

    expect((await screen.findByTestId('fp-map')).getAttribute('data-mode')).toBe('trip');
    expect(await screen.findByText('上海')).toBeTruthy();
    expect(screen.getByText('杭州')).toBeTruthy();

    // 每行都能直接看照片，不再只有「进入行程」一条路
    expect(screen.getByRole('button', { name: '查看上海的照片' })).toBeTruthy();
    expect(screen.getByRole('button', { name: '查看杭州的照片' })).toBeTruthy();
    expect(screen.getAllByTitle('进入行程')).toHaveLength(2);

    fireEvent.click(screen.getByRole('button', { name: /回放足迹/ }));
    await waitFor(() => expect(screen.getByTestId('fp-play').textContent).toBe('1'));

    // 点时间线行仍然是在地图上定位，而不是打开抽屉
    fireEvent.click(screen.getByText('上海'));
    await waitFor(() => expect(screen.getByTestId('fp-focus').textContent).toBe('1'));
  });

  it('切到按城市后点城市节点：打开该城市的 CityDrawer（照片上传入口齐全）', async () => {
    api.getTripsMap.mockResolvedValue([SHANGHAI]);

    renderPage();

    await screen.findByTestId('fp-map');
    fireEvent.click(screen.getByRole('radio', { name: '按城市' }));
    await waitFor(() =>
      expect(screen.getByTestId('fp-map').getAttribute('data-mode')).toBe('city'),
    );

    fireEvent.click(screen.getByTestId('fp-city-node'));

    await waitFor(() => expect(drawerTitle()).toContain('上海'));
    expect(await screen.findByRole('button', { name: /上传/ })).toBeTruthy();
    // 实际支出来自 getExpenseOverview：城市详情要讲清预算 vs 实际，而不是只重复行程字段
    expect(await screen.findByText(/实际记账 ¥120/)).toBeTruthy();
  });

  it('时间线的「照片」按钮打开对应城市，且不触发行定位', async () => {
    api.getTripsMap.mockResolvedValue([SHANGHAI, HANGZHOU]);

    renderPage();

    fireEvent.click(await screen.findByRole('button', { name: '查看杭州的照片' }));

    await waitFor(() => expect(drawerTitle()).toContain('杭州'));
    expect(await screen.findByRole('button', { name: /上传/ })).toBeTruthy();
    await waitFor(() => expect(api.listPhotos).toHaveBeenCalledWith(2));
    // stopPropagation：打开照片不应顺带把地图定位到该行程
    expect(screen.getByTestId('fp-focus').textContent).toBe('');
  });

  it('加载失败显示错误与重试，重试后恢复时间线（不伪装成空足迹）', async () => {
    api.getTripsMap.mockRejectedValueOnce(new Error('足迹接口炸了'));
    api.getTripsMap.mockResolvedValueOnce([SHANGHAI]);

    renderPage();

    expect(await screen.findByText('足迹接口炸了')).toBeTruthy();
    expect(screen.queryByTestId('footprint-empty')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText('上海')).toBeTruthy();
    expect(screen.queryByText('足迹接口炸了')).toBeNull();
    expect(screen.getByTestId('fp-map')).toBeTruthy();
  });

  it('没有已打卡足迹时给出空态与单一主操作，不渲染地图', async () => {
    api.getTripsMap.mockResolvedValue([point({ visited: false })]);

    renderPage();

    expect(await screen.findByTestId('footprint-empty')).toBeTruthy();
    expect(screen.getByTestId('footprint-map-empty')).toBeTruthy();
    expect(screen.queryByTestId('fp-map')).toBeNull();
  });

  it('侧栏可切到足迹记录与旅行日记：列表来自 footprint/diary 接口', async () => {
    api.getTripsMap.mockResolvedValue([SHANGHAI]);
    api.listFootprints.mockResolvedValue({
      items: [
        {
          id: 9,
          placeName: '西湖',
          cityName: '杭州',
          visitedAt: '2026-11-20T10:30:00',
          source: 'manual',
        },
      ],
      pagination: null,
    });
    api.listDiaries.mockResolvedValue({
      items: [
        {
          id: 3,
          diaryDate: '2026-11-20',
          content: '今天绕着西湖走了一圈，风很舒服。',
        },
      ],
      pagination: null,
    });

    renderPage();

    fireEvent.click(await screen.findByRole('radio', { name: '足迹' }));
    expect(await screen.findByText('西湖')).toBeTruthy();
    expect(screen.getByText('手工')).toBeTruthy();

    fireEvent.click(screen.getByRole('radio', { name: '日记' }));
    expect(await screen.findByText(/今天绕着西湖走了一圈/)).toBeTruthy();
  });

  it('足迹记录可编辑：弹窗预填、保存调用 PUT 后刷新列表', async () => {
    api.getTripsMap.mockResolvedValue([SHANGHAI]);
    api.listFootprints.mockResolvedValue({
      items: [
        {
          id: 9,
          placeName: '西湖',
          cityName: '杭州',
          visitedAt: '2026-11-20T10:30:00',
          source: 'manual',
          province: null,
        },
      ],
      pagination: null,
    });

    renderPage();

    fireEvent.click(await screen.findByRole('radio', { name: '足迹' }));
    expect(await screen.findByText('西湖')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: '编辑 西湖' }));
    expect(await screen.findByTestId('footprint-form-modal')).toBeTruthy();
    expect((screen.getByPlaceholderText('例如 西湖') as HTMLInputElement).value).toBe('西湖');
    expect((screen.getByPlaceholderText('例如 杭州') as HTMLInputElement).value).toBe('杭州');

    fireEvent.click(screen.getByTestId('footprint-form-submit'));

    await waitFor(() =>
      expect(api.updateFootprint).toHaveBeenCalledWith(
        9,
        expect.objectContaining({
          placeName: '西湖',
          cityName: '杭州',
          province: '',
          visitedAt: '2026-11-20T10:30:00',
          tags: [],
        }),
      ),
    );
    expect(await screen.findByText('已更新足迹')).toBeTruthy();
    await waitFor(() => expect(api.listFootprints).toHaveBeenCalledTimes(2));
  });

  it('添加足迹：共享弹窗提交 createFootprint 后刷新列表', async () => {
    api.getTripsMap.mockResolvedValue([SHANGHAI]);

    renderPage();

    fireEvent.click(await screen.findByRole('radio', { name: '足迹' }));
    fireEvent.click(await screen.findByRole('button', { name: /添加足迹/ }));
    expect(await screen.findByTestId('footprint-form-modal')).toBeTruthy();

    fireEvent.change(screen.getByPlaceholderText('例如 西湖'), { target: { value: '鼓浪屿' } });
    fireEvent.click(screen.getByTestId('footprint-form-submit'));

    await waitFor(() =>
      expect(api.createFootprint).toHaveBeenCalledWith(
        expect.objectContaining({ placeName: '鼓浪屿', transportMode: null, tags: [] }),
      ),
    );
    expect(await screen.findByText('已添加足迹')).toBeTruthy();
    await waitFor(() => expect(api.listFootprints).toHaveBeenCalledTimes(2));
  });
});
