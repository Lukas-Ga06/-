import { test } from '@playwright/test';
import { expect } from './support';

/**
 * 足迹省份地图（M4）：GeoJSON 加载失败 → 重试 → 恢复。
 *
 * 用 `page.route` 让第一次 `/geo/china-provinces.json` 返回 500，第二次放行。
 * 断的是「失败不缓存」这条真实分支：`ensureMapRegistered` 在 catch 里把模块级
 * promise 清空，重试必须重新发请求；如果哪天忘了清缓存，本用例会停在错误态。
 *
 * 拦截而不是改网络：拦截是确定性的，没有真实网络与超时抖动（R6 也不触网）。
 */
test('GeoJSON 失败给出错误态，重试后地图恢复且失败不被缓存', async ({ page }) => {
  let geoRequests = 0;
  await page.route('**/geo/china-provinces.json', async (route) => {
    geoRequests += 1;
    if (geoRequests === 1) {
      await route.fulfill({ status: 500, contentType: 'text/plain', body: 'fail-once' });
      return;
    }
    await route.continue();
  });

  await page.goto('/footprint/stats');
  const errorCard = page.getByRole('alert').filter({ hasText: '地图数据加载失败' });
  await expect(errorCard).toBeVisible({ timeout: 15_000 });
  expect(geoRequests).toBe(1);

  await errorCard.getByRole('button', { name: '重试' }).click();

  // 恢复的标志是 echarts 真的初始化出画布（错误卡消失只说明状态被清掉）
  await expect(page.locator('[data-testid="province-map-canvas"] canvas')).toBeVisible({
    timeout: 15_000,
  });
  await expect(errorCard).toHaveCount(0);
  expect(geoRequests).toBe(2);
});

/**
 * M4 的地图是增强导航：省份筛选的键盘入口在记录页筛选栏，canvas 本身不参与 Tab 顺序。
 * 这条用例把「不构成键盘陷阱」钉住，免得以后 a11y 白名单扩到 /footprint/stats 时先怀疑 canvas。
 */
test('地图 canvas 不进入 Tab 顺序，键盘焦点不会被地图吞掉', async ({ page }) => {
  await page.goto('/footprint/stats');
  await expect(page.locator('[data-testid="province-map-canvas"] canvas')).toBeVisible({
    timeout: 15_000,
  });

  const focusable = await page.evaluate(() => {
    const canvas = document.querySelector('[data-testid="province-map-canvas"] canvas');
    const host = document.querySelector('[data-testid="province-map-canvas"]');
    return [canvas, host].some(
      (element) => element instanceof HTMLElement && element.tabIndex >= 0,
    );
  });
  expect(focusable).toBe(false);

  // 连按 Tab：每一步都确认焦点没有落到 canvas 上（不是只看最后一次）
  for (let index = 0; index < 6; index += 1) {
    await page.keyboard.press('Tab');
    expect(await page.evaluate(() => document.activeElement?.tagName)).not.toBe('CANVAS');
  }
});
