import fs from 'node:fs/promises';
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

/**
 * 导入导出 round-trip（M5）：导出直链下载 → 原文件 overwrite 覆盖 → skip 跳过 →
 * 把 username 改成别人的同结构文件必须看到 403 文案（错误没有被吞）。
 * 报告计数按「导出文件里的全部足迹」算：本套件只有本用例创建足迹，stamp 保证互不干扰。
 */
test('足迹导入导出：导出 JSON → overwrite 更新 → skip 跳过 → 他人文件 403', async ({
  page,
}, testInfo) => {
  const stamp = Date.now();
  const places = [`e2e导出一-${stamp}`, `e2e导出二-${stamp}`];
  const ids: number[] = [];
  for (const [index, place] of places.entries()) {
    const created = await page.request.post('/api/footprints', {
      data: {
        placeName: place,
        cityName: '杭州',
        province: '浙江省',
        visitedAt: `2026-03-0${index + 1}T10:00:00`,
        transportMode: 'train',
        stayDays: 1,
        tags: ['e2e'],
      },
    });
    await expectOk(created, '创建导入导出测试足迹');
    ids.push((await created.json()).data.id as number);
  }

  try {
    // 1) 导出：a[download] 直链由浏览器下载，Cookie 自动带上；保存到测试输出目录
    await page.goto('/footprint/records');
    await expect(page.getByTestId('records-view-switch')).toBeVisible();
    await page.getByTestId('records-export').click();
    const downloadPromise = page.waitForEvent('download');
    await page.getByRole('menuitem', { name: '导出 JSON' }).click();
    const exported = testInfo.outputPath('footprints.json');
    await (await downloadPromise).saveAs(exported);

    const bundle = JSON.parse(await fs.readFile(exported, 'utf8')) as {
      username: string;
      footprints: { placeName: string }[];
    };
    expect(bundle.username).toBe('demo');
    const exportedPlaces = bundle.footprints.map((row) => row.placeName);
    for (const place of places) expect(exportedPlaces).toContain(place);
    // 导出即全量：报告计数按文件自身条数断言，不依赖本套件此时库里只有本用例的 2 条
    const exportedCount = bundle.footprints.length;
    expect(exportedCount).toBeGreaterThanOrEqual(2);

    // 2) overwrite：文件内每条都命中已存在足迹 → updated = 文件条数
    await page.getByTestId('records-import').click();
    const dialog = page.getByRole('dialog', { name: '导入足迹' });
    await dialog.locator('input[type=file]').setInputFiles(exported);
    await expect(dialog.locator('.ant-upload-list-item-name')).toHaveText('footprints.json');
    await dialog.getByRole('radio', { name: /覆盖重复/ }).check();
    await dialog.getByRole('button', { name: '开始导入' }).click();
    await expect(dialog.getByTestId('import-report-updated')).toHaveText(String(exportedCount));

    // 3) skip：同一文件再导一次 → skipped = 文件条数
    await dialog.getByRole('radio', { name: '跳过重复' }).check();
    await dialog.getByRole('button', { name: '开始导入' }).click();
    await expect(dialog.getByTestId('import-report-skipped')).toHaveText(String(exportedCount));

    // 4) 账号不符：同结构 JSON 只改 username → 403 文案必须可见
    const foreign = testInfo.outputPath('other-user.json');
    await fs.writeFile(foreign, JSON.stringify({ ...bundle, username: 'someone-else' }));
    await dialog.locator('input[type=file]').setInputFiles(foreign);
    await expect(dialog.locator('.ant-upload-list-item-name')).toHaveText('other-user.json');
    await dialog.getByRole('button', { name: '开始导入' }).click();
    await expect(dialog.getByText('文件属于其他账号，不能导入当前账号。')).toBeVisible();
  } finally {
    for (const id of ids) await page.request.delete(`/api/footprints/${id}`);
  }
});
