// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App } from 'antd';
import CityPlaceDrawer from './CityPlaceDrawer';
import type { TripCity, TripPlace } from '../../../types/trip';

const api = vi.hoisted(() => ({
  listTripCities: vi.fn(),
  createTripCity: vi.fn(),
  deleteTripCity: vi.fn(),
  reorderTripCities: vi.fn(),
  listTripPlaces: vi.fn(),
  createTripPlace: vi.fn(),
  deleteTripPlace: vi.fn(),
  searchPlaces: vi.fn(),
}));

vi.mock('../../../api/city', () => ({
  listTripCities: api.listTripCities,
  createTripCity: api.createTripCity,
  deleteTripCity: api.deleteTripCity,
  reorderTripCities: api.reorderTripCities,
}));
vi.mock('../../../api/place', () => ({
  listTripPlaces: api.listTripPlaces,
  createTripPlace: api.createTripPlace,
  deleteTripPlace: api.deleteTripPlace,
  searchPlaces: api.searchPlaces,
}));

function city(patch: Partial<TripCity> = {}): TripCity {
  return {
    id: 1,
    tripId: 7,
    cityName: '杭州',
    sortOrder: 1,
    source: 'manual',
    ...patch,
  };
}

function place(patch: Partial<TripPlace> = {}): TripPlace {
  return {
    id: 11,
    tripId: 7,
    tripCityId: 1,
    name: '西湖',
    address: '杭州市西湖区',
    latitude: 30.24,
    longitude: 120.15,
    source: 'amap',
    ...patch,
  };
}

function renderDrawer() {
  return render(
    <App>
      <CityPlaceDrawer tripId={7} open onClose={() => undefined} />
    </App>,
  );
}

beforeEach(() => {
  api.listTripCities.mockResolvedValue([city(), city({ id: 2, cityName: '上海', sortOrder: 2 })]);
  api.listTripPlaces.mockResolvedValue([place()]);
  api.createTripCity.mockResolvedValue(city({ id: 3, cityName: '苏州', sortOrder: 3 }));
  api.reorderTripCities.mockResolvedValue([]);
  api.searchPlaces.mockResolvedValue([]);
  api.createTripPlace.mockResolvedValue(place({ id: 12, name: '灵隐寺' }));
  api.deleteTripPlace.mockResolvedValue(undefined);
});

afterEach(() => {
  cleanup();
  Object.values(api).forEach((fn) => fn.mockReset());
});

describe('CityPlaceDrawer · 城市与地点（P0-2）', () => {
  it('打开抽屉即加载城市与地点，按后端顺序展示', async () => {
    renderDrawer();

    expect(await screen.findByText('杭州')).toBeTruthy();
    expect(screen.getByText('上海')).toBeTruthy();
    expect(await screen.findByText('西湖')).toBeTruthy();
    expect(screen.getByText('高德')).toBeTruthy();
  });

  it('新增城市后重新拉取列表', async () => {
    renderDrawer();
    await screen.findByText('杭州');

    fireEvent.change(screen.getByPlaceholderText('城市名，例如 杭州'), {
      target: { value: '苏州' },
    });
    const addCityButton = screen
      .getAllByRole('button')
      .find(
        (button) => button.textContent?.includes('添加') && !button.textContent.includes('手工'),
      );
    expect(addCityButton).toBeTruthy();
    fireEvent.click(addCityButton!);

    await waitFor(() =>
      expect(api.createTripCity).toHaveBeenCalledWith(
        7,
        expect.objectContaining({ cityName: '苏州' }),
      ),
    );
    await waitFor(() => expect(api.listTripCities).toHaveBeenCalledTimes(2));
  });

  it('上移城市提交全量顺序，避免局部重排的并发问题', async () => {
    renderDrawer();
    await screen.findByText('上海');

    fireEvent.click(screen.getByRole('button', { name: '上移 上海' }));

    await waitFor(() => expect(api.reorderTripCities).toHaveBeenCalledWith(7, [2, 1]));
  });

  it('删除地点调用删除接口并刷新', async () => {
    renderDrawer();
    await screen.findByText('西湖');

    fireEvent.click(screen.getByRole('button', { name: '删除 西湖' }));
    fireEvent.click(await screen.findByRole('button', { name: /^删\s*除$/ }));

    await waitFor(() => expect(api.deleteTripPlace).toHaveBeenCalledWith(11));
  });
});
