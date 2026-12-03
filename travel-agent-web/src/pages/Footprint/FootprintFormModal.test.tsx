// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App } from 'antd';
import FootprintFormModal from './FootprintFormModal';
import type { Footprint } from '../../types/footprint';

const api = vi.hoisted(() => ({
  createFootprint: vi.fn(),
  updateFootprint: vi.fn(),
  listTags: vi.fn(),
}));

vi.mock('../../api/footprint', () => ({
  createFootprint: api.createFootprint,
  updateFootprint: api.updateFootprint,
  listTags: api.listTags,
}));

function footprint(patch: Partial<Footprint> = {}): Footprint {
  return {
    id: 7,
    placeName: '外滩',
    cityName: '上海',
    visitedAt: '2026-03-05T18:40:00',
    province: null,
    district: null,
    stayDays: null,
    companions: null,
    transportMode: null,
    perCapitaCost: null,
    tags: ['出差'],
    ...patch,
  };
}

function renderModal(overrides: Partial<React.ComponentProps<typeof FootprintFormModal>> = {}) {
  const onSaved = vi.fn();
  const onClose = vi.fn();
  render(
    <App>
      <FootprintFormModal open mode="create" onClose={onClose} onSaved={onSaved} {...overrides} />
    </App>,
  );
  return { onSaved, onClose };
}

beforeEach(() => {
  api.listTags.mockResolvedValue([{ id: 1, name: '蜜月', usageCount: 2 }]);
});

afterEach(() => {
  cleanup();
  Object.values(api).forEach((mock) => mock.mockReset());
});

describe('FootprintFormModal · 新增', () => {
  it('默认值可直接提交，createFootprint 载荷与旧表单一致', async () => {
    const { onSaved } = renderModal();

    fireEvent.change(screen.getByPlaceholderText('例如 西湖'), { target: { value: '鼓浪屿' } });
    fireEvent.click(screen.getByTestId('footprint-form-submit'));

    await waitFor(() =>
      expect(api.createFootprint).toHaveBeenCalledWith(
        expect.objectContaining({
          placeName: '鼓浪屿',
          cityName: null,
          province: null,
          district: null,
          note: null,
          stayDays: null,
          transportMode: null,
          perCapitaCost: null,
          tags: [],
        }),
      ),
    );
    const payload = api.createFootprint.mock.calls[0][0] as { visitedAt: string };
    expect(payload.visitedAt).toMatch(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}$/);
    expect(await screen.findByText('已添加足迹')).toBeTruthy();
    expect(onSaved).toHaveBeenCalledTimes(1);
  });

  it('必填项为空不发请求', async () => {
    renderModal();

    fireEvent.click(screen.getByTestId('footprint-form-submit'));

    expect(await screen.findByText('请填写到访地点')).toBeTruthy();
    expect(api.createFootprint).not.toHaveBeenCalled();
  });
});

describe('FootprintFormModal · 编辑', () => {
  it('打开即预填，提交全部可编辑字段：字符串空串清空、数值 null 不改', async () => {
    renderModal({ mode: 'edit', footprint: footprint() });

    expect((screen.getByPlaceholderText('例如 西湖') as HTMLInputElement).value).toBe('外滩');
    expect((screen.getByPlaceholderText('例如 杭州') as HTMLInputElement).value).toBe('上海');
    expect(screen.getByText('出差')).toBeTruthy();

    fireEvent.click(screen.getByTestId('footprint-form-submit'));

    await waitFor(() =>
      expect(api.updateFootprint).toHaveBeenCalledWith(
        7,
        expect.objectContaining({
          placeName: '外滩',
          cityName: '上海',
          province: '',
          district: '',
          note: '',
          transportMode: '',
          latitude: null,
          longitude: null,
          stayDays: null,
          companions: null,
          perCapitaCost: null,
          tags: ['出差'],
        }),
      ),
    );
    const payload = api.updateFootprint.mock.calls[0][1] as { visitedAt: string };
    expect(payload.visitedAt).toBe('2026-03-05T18:40:00');
    expect(await screen.findByText('已更新足迹')).toBeTruthy();
  });

  it('失败展示后端 message，不调用 onSaved', async () => {
    api.updateFootprint.mockRejectedValue(new Error('省份必须是 34 个省级行政区全称之一'));
    const { onSaved } = renderModal({ mode: 'edit', footprint: footprint() });

    fireEvent.click(screen.getByTestId('footprint-form-submit'));

    expect(await screen.findByText('省份必须是 34 个省级行政区全称之一')).toBeTruthy();
    expect(onSaved).not.toHaveBeenCalled();
  });
});
