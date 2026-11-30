// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import WishlistPage from './WishlistPage';
import type { Wishlist } from '../../types/wishlist';

const api = vi.hoisted(() => ({
  listWishlists: vi.fn(),
  createWishlist: vi.fn(),
  updateWishlist: vi.fn(),
  deleteWishlist: vi.fn(),
  archiveWishlist: vi.fn(),
  fulfillWishlist: vi.fn(),
}));

vi.mock('../../api/wishlist', () => ({
  listWishlists: api.listWishlists,
  createWishlist: api.createWishlist,
  updateWishlist: api.updateWishlist,
  deleteWishlist: api.deleteWishlist,
  archiveWishlist: api.archiveWishlist,
  fulfillWishlist: api.fulfillWishlist,
}));

vi.mock('../../components/AppShell', () => ({
  default: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
}));

function wish(patch: Partial<Wishlist> = {}): Wishlist {
  return {
    id: 1,
    title: '去冰岛看极光',
    destination: '雷克雅未克',
    note: '冬天去',
    targetYear: 2027,
    status: 'pending',
    ...patch,
  };
}

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/footprint/wishlist']}>
      <App>
        <WishlistPage />
      </App>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  api.listWishlists.mockResolvedValue([wish()]);
  api.createWishlist.mockResolvedValue(wish({ id: 2, title: '去挪威' }));
  api.fulfillWishlist.mockResolvedValue(wish({ status: 'fulfilled', footprintId: 9 }));
  api.archiveWishlist.mockResolvedValue(wish({ status: 'archived' }));
  api.updateWishlist.mockResolvedValue(wish());
  api.deleteWishlist.mockResolvedValue(undefined);
});

afterEach(() => {
  cleanup();
  Object.values(api).forEach((mock) => mock.mockReset());
});

describe('WishlistPage', () => {
  it('默认加载待实现心愿；切换分段按状态重新请求', async () => {
    renderPage();

    expect(await screen.findByTestId('wishlist-card')).toBeTruthy();
    expect(api.listWishlists).toHaveBeenCalledWith('pending');
    expect(screen.getByText('去冰岛看极光')).toBeTruthy();
    expect(screen.getByText('雷克雅未克')).toBeTruthy();
    expect(screen.getByText('2027 年')).toBeTruthy();

    api.listWishlists.mockResolvedValue([wish({ id: 3, status: 'fulfilled', footprintId: 9 })]);
    fireEvent.click(screen.getByText('已实现'));

    await waitFor(() => expect(api.listWishlists).toHaveBeenLastCalledWith('fulfilled'));
    expect(await screen.findByText('已生成足迹 #9')).toBeTruthy();
  });

  it('添加心愿：提交标题/目的地/目标年份/备注', async () => {
    renderPage();
    await screen.findByTestId('wishlist-card');

    fireEvent.click(screen.getByTestId('wishlist-add'));
    fireEvent.change(await screen.findByPlaceholderText('例如 去冰岛看极光'), {
      target: { value: '去挪威看峡湾' },
    });
    fireEvent.change(screen.getByPlaceholderText('例如 雷克雅未克'), {
      target: { value: '奥斯陆' },
    });
    fireEvent.change(screen.getByPlaceholderText('为什么想去、和谁去…'), {
      target: { value: '夏天去' },
    });
    fireEvent.click(screen.getByText(/保\s*存/));

    await waitFor(() =>
      expect(api.createWishlist).toHaveBeenCalledWith({
        title: '去挪威看峡湾',
        destination: '奥斯陆',
        note: '夏天去',
        targetYear: null,
      }),
    );
  });

  it('生成足迹：弹窗预填心愿标题与目的地，提交后调用 fulfill', async () => {
    renderPage();
    await screen.findByTestId('wishlist-card');

    fireEvent.click(screen.getByTestId('wishlist-fulfill-1'));

    const place = (await screen.findByPlaceholderText('例如 蓝湖温泉')) as HTMLInputElement;
    const city = screen.getByPlaceholderText('例如 格林达维克') as HTMLInputElement;
    expect(place.value).toBe('去冰岛看极光');
    expect(city.value).toBe('雷克雅未克');

    fireEvent.change(place, { target: { value: '蓝湖温泉' } });
    fireEvent.click(screen.getByText('生成足迹'));

    await waitFor(() =>
      expect(api.fulfillWishlist).toHaveBeenCalledWith(
        1,
        expect.objectContaining({ placeName: '蓝湖温泉', cityName: '雷克雅未克' }),
      ),
    );
    const payload = api.fulfillWishlist.mock.calls[0][1] as { visitedAt: string };
    expect(payload.visitedAt).toMatch(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}$/);
  });

  it('归档调用 archiveWishlist；已实现/已归档不显示实现与归档按钮', async () => {
    api.listWishlists.mockResolvedValue([
      wish({ id: 1, status: 'pending' }),
      wish({ id: 2, title: '去挪威', status: 'fulfilled', footprintId: 8 }),
    ]);
    renderPage();
    await screen.findAllByTestId('wishlist-card');

    const pendingCard = screen.getAllByTestId('wishlist-card')[0];
    fireEvent.click(within(pendingCard).getByText(/归\s*档/));
    await waitFor(() => expect(api.archiveWishlist).toHaveBeenCalledWith(1));

    await screen.findAllByTestId('wishlist-card');
    expect(screen.queryAllByText('去过了，生成足迹')).toHaveLength(1);
  });
});
