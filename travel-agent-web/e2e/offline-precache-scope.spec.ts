import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from '@playwright/test';
import { expect } from './support';
import { setCdpOffline } from './support-device';

const webRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const EVIDENCE_DIR = path.join(webRoot, '..', '.evidence', 'offline-scope-20261130');

/**
 * 离线范围（生产口径：Service Worker 开启）。
 *
 * `vite.config.ts` 的 globIgnores 把 Records/Profile/Stats/Wishlist/Knowledge 与
 * echarts-map 移出 precache，离线只保证「主路由 + 已打开过的行程抽屉」。
 * 本用例把这条口径钉在真实浏览器里：
 * - / 由 precache 的 app shell 渲染；
 * - /footprint/stats、/knowledge 的懒加载 chunk 不在 precache，离线打开落到 ErrorBoundary
 *   （「页面出错了」+「刷新页面」，后者离线无效），不是优雅降级。
 *
 * 默认套件刻意 block Service Worker；这条用例单独 allow，因此放在 network 套件，
 * 由 `npm run test:e2e:network` 显式触发，不拖慢 CI 默认门禁。
 */
test.describe('离线范围（Service Worker 开启）', () => {
  test.use({ serviceWorkers: 'allow' });

  test('主路由可离线渲染；/footprint/stats 与 /knowledge 落到错误边界', async ({
    context,
    page,
  }) => {
    fs.mkdirSync(EVIDENCE_DIR, { recursive: true });

    await page.goto('/');
    await expect(page.locator('.dash-greeting')).toBeVisible({ timeout: 20_000 });

    // 第一次加载只注册 SW；active 之后再导航一次才会出现 controller。
    // 注意用 expect.poll：page.waitForFunction 会把 async 函数的 Promise 当 truthy，立即返回。
    await expect
      .poll(
        () =>
          page.evaluate(
            async () => (await navigator.serviceWorker.getRegistration())?.active?.state ?? null,
          ),
        { timeout: 20_000 },
      )
      .toBe('activated');
    if (!(await page.evaluate(() => navigator.serviceWorker.controller != null))) {
      await page.reload();
      await expect(page.locator('.dash-greeting')).toBeVisible({ timeout: 20_000 });
    }
    await expect
      .poll(() => page.evaluate(() => navigator.serviceWorker.controller != null), {
        timeout: 20_000,
      })
      .toBe(true);
    // 等 precache 把 index.html 写进去，避免竞态下离线导航拿不到 app shell
    await expect
      .poll(
        () =>
          page.evaluate(async () => {
            const keys = await caches.keys();
            const name = keys.find((key) => key.includes('precache'));
            if (!name) return false;
            const cache = await caches.open(name);
            const requests = await cache.keys();
            return requests.some((request) => new URL(request.url).pathname === '/index.html');
          }),
        { timeout: 20_000 },
      )
      .toBe(true);

    const session = await context.newCDPSession(page);
    await session.send('Network.enable');
    await setCdpOffline(session, true);
    await expect(page.getByTestId('offline-banner')).toBeVisible({ timeout: 10_000 });

    // 被排除的页面：懒加载 chunk 拿不到 → ErrorBoundary（不是优雅降级）
    await page.goto('/footprint/stats', { waitUntil: 'domcontentloaded' });
    await expect(page.getByText('页面出错了')).toBeVisible({ timeout: 15_000 });
    await expect(page.locator('.route-error-subtitle')).toContainText('Unable to preload');
    await page.screenshot({ path: path.join(EVIDENCE_DIR, '01-stats-offline-error.png') });

    await page.goto('/knowledge', { waitUntil: 'domcontentloaded' });
    await expect(page.getByText('页面出错了')).toBeVisible({ timeout: 15_000 });
    await expect(page.locator('.route-error-subtitle')).toContainText('Unable to preload');
    await page.screenshot({ path: path.join(EVIDENCE_DIR, '02-knowledge-offline-error.png') });

    // 主路由：precache 的 app shell 仍能渲染（离线横幅 + 首页内容）
    await page.goto('/', { waitUntil: 'domcontentloaded' });
    await expect(page.locator('.dash-greeting')).toBeVisible({ timeout: 20_000 });
    await expect(page.getByText('页面出错了')).toHaveCount(0);
    await page.screenshot({ path: path.join(EVIDENCE_DIR, '03-home-offline.png') });

    await setCdpOffline(session, false);
  });
});
