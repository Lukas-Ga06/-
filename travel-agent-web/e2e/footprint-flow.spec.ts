import { test } from '@playwright/test';
import { expect, expectOk } from './support';

/**
 * 足迹全链路（收尾验收）：记录足迹 → 上传照片 → 筛选 → 时间线。
 *
 * 数据准备走 API（与 smoke 建行程同一约定），页面只做用户真正会看到的读取与切换：
 * 记录墙按 province/keyword 筛选、足迹页照片抽屉、时间线视图。这样既覆盖后端真实链路，
 * 又不依赖表单控件的像素级交互。
 */
test('足迹全链路：记录 → 传照片 → 筛选 → 时间线', async ({ page }) => {
  const place = `e2e西湖-${Date.now()}`;
  const created = await page.request.post('/api/footprints', {
    data: {
      placeName: place,
      cityName: '杭州',
      province: '浙江省',
      visitedAt: '2026-12-02T10:00:00',
      transportMode: 'train',
      stayDays: 2,
      tags: ['e2e'],
    },
  });
  await expectOk(created, '创建足迹 POST /api/footprints');
  const footprintId = (await created.json()).data.id as number;

  try {
    // 1x1 PNG：只验证上传/缩略图链路与页面可读，不追求画质
    const png = Buffer.from(
      'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==',
      'base64',
    );
    const uploaded = await page.request.post(`/api/footprints/${footprintId}/photos`, {
      multipart: {
        file: { name: 'e2e.png', mimeType: 'image/png', buffer: png },
      },
    });
    await expectOk(uploaded, '上传足迹照片 POST /api/footprints/{id}/photos');
    expect((await uploaded.json()).data.thumbUrl).toContain('variant=thumb');

    // 2) 记录墙：URL 筛选可分享，命中刚记录的足迹
    const filterUrl = `/footprint/records?province=${encodeURIComponent('浙江省')}&keyword=${encodeURIComponent(place)}`;
    await page.goto(filterUrl);
    await expect(page.getByTestId('records-view-switch')).toBeVisible();
    await expect(page.getByText(place)).toBeVisible();

    // 3) 足迹页照片抽屉：缩略图实际渲染出来
    await page.goto('/footprint');
    await page.getByTestId('footprint-aside-switch').getByText('足迹', { exact: true }).click();
    await expect(page.getByText(place)).toBeVisible();
    await page.getByRole('button', { name: `查看 ${place} 的照片` }).click();
    await expect(page.locator('.fpw-grid img')).toHaveCount(1);
    await page.keyboard.press('Escape');

    // 4) 时间线：同一筛选下切换视图仍看得到这条
    await page.goto(filterUrl);
    await page.getByTestId('records-view-switch').getByText('时间线', { exact: true }).click();
    await expect(page.getByText(place)).toBeVisible();
  } finally {
    await page.request.delete(`/api/footprints/${footprintId}`);
  }
});
