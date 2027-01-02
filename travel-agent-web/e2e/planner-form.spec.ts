import { test } from '@playwright/test';
import { expect, expectOk } from './support';
import { DRAFT_STORAGE_KEY } from '../src/pages/Planner/planDraft';

/**
 * 结构化规划表单闭环（规则路径，不依赖 LLM）：
 * 三步填需求（§8.3）→ POST /api/agent/stream（fetch SSE，非 GET EventSource）→ 方案确认弹窗 → 确认 → 新行程页。
 *
 * 登录态来自 globalSetup 的 storageState，用例不再各自调 /api/auth/login
 * （否则每轮 8 次 auth 请求，两轮必触发 10/300s 的 IP 限流）。
 * 定位优先 data-testid / role：planner-destination、planner-next、planner-submit、
 * plan-diff-dialog、plan-diff-confirm。
 * 内置目录城市选「上海」：无 LLM 时规则引擎也能生成可确认方案。
 */

function waitForPlanStream(page: import('@playwright/test').Page) {
  return page.waitForResponse(
    (r) => r.url().includes('/api/agent/stream') && r.request().method() === 'POST',
  );
}

test('攻略整合模式：空继续校验 → 三步填表 → POST 流式 → 确认 → 新行程', async ({ page }) => {
  await page.goto('/planner');
  const destination = page.getByTestId('planner-destination');
  await expect(destination).toBeVisible({ timeout: 15_000 });

  // 边界：第 1 步未填目的地就继续 → 原地提示，不进入下一步也不发请求
  await page.getByTestId('planner-next').click();
  await expect(page.getByTestId('planner-required-hint')).toContainText('先填写目的地');
  await expect(page.getByTestId('planner-step-indicator')).toContainText('步骤 1/3');

  // 第 1 步：目的地 + 天数（攻略模式允许稍后再补正文）
  await destination.fill('上海');
  const days = page.getByPlaceholder('几天？');
  await days.fill('3');
  await days.press('Tab');
  await page.getByTestId('planner-next').click();
  await expect(page.getByTestId('planner-step-indicator')).toContainText('步骤 2/3');

  // 第 2 步：攻略正文（填写攻略模式表单，默认即攻略整合模式）
  await page.getByPlaceholder(/标题或来源/).fill('四人游 PRIVATE_TITLE');
  await page
    .getByPlaceholder('粘贴攻略正文……')
    .fill(
      '四人游，预算500，请替我记账 PRIVATE_GUIDE。https://example.org/share?key=PRIVATE_LINK 第一天上午外滩，中午南京路吃生煎，下午豫园，晚上陆家嘴夜景。第二天上海博物馆、田子坊、新天地。第三天迪士尼。住宿人民广场附近。',
    );
  await page.getByTestId('planner-next').click();

  // 第 3 步：确认结构化摘要后再生成
  await expect(page.getByTestId('planner-step-indicator')).toContainText('步骤 3/3');
  await expect(page.getByTestId('planner-summary')).toContainText('上海');

  await page.getByTestId('planner-save-draft').click();
  const stored = await page.evaluate(() => JSON.stringify([localStorage, sessionStorage]));
  expect(stored).toContain('上海');
  expect(stored).not.toMatch(/PRIVATE_GUIDE|PRIVATE_TITLE|PRIVATE_LINK/);

  // 表单只走 POST，原文也不进入请求体。
  const streamResponse = waitForPlanStream(page);
  await page.getByTestId('planner-submit').click();
  const resp = await streamResponse;
  await expectOk(resp, 'POST /api/agent/stream（攻略整合）');
  expect(resp.headers()['content-type']).toContain('text/event-stream');
  expect(resp.request().url()).not.toContain('?');
  expect(resp.request().postData()).not.toMatch(/PRIVATE_GUIDE|PRIVATE_TITLE|PRIVATE_LINK/);
  expect(resp.request().postDataJSON()).toMatchObject({
    scope: 'planner',
    planningInput: { adults: 1, kids: 0, destination: '上海', days: 3 },
  });
  expect(resp.request().postDataJSON().planningInput.budgetCny).toBeUndefined();

  // 规则引擎生成方案 → 确认弹窗（Human-in-the-loop）：外层用 role=dialog，内容区用 testid
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible({ timeout: 25_000 });
  await expect(dialog).toContainText('方案确认');
  await expect(page.getByTestId('plan-diff-dialog')).toBeVisible();
  await expect
    .poll(() => page.evaluate((key) => localStorage.getItem(key), DRAFT_STORAGE_KEY))
    .toBeNull();

  // 确认 → 新建行程并跳转行程页
  await page.getByTestId('plan-diff-confirm').click();
  await page.waitForURL(/\/trip\/\d+/, { timeout: 25_000 });
  // 路书导出按设计 P1-05 收进「更多行程操作」二级菜单（2026-11-20 按新布局修正断言）
  await page.getByRole('button', { name: '更多行程操作' }).click();
  await expect(page.getByRole('menuitem', { name: /导出路书 PDF/ })).toBeVisible({
    timeout: 15_000,
  });
});

test('从零规划模式：三步填目的地与天数 → 生成 → 确认 → 新行程', async ({ page }) => {
  await page.goto('/planner');
  const destination = page.getByTestId('planner-destination');
  await expect(destination).toBeVisible({ timeout: 15_000 });

  // 第 1 步：目的地 + 天数
  await destination.fill('上海');
  const days = page.getByPlaceholder('几天？');
  await days.fill('2');
  await days.press('Tab');
  await page.getByTestId('planner-next').click();

  // 第 2 步切到从零模式，特别要求与人数冲突时必须核对。
  await page.getByRole('button', { name: /我还没有攻略/ }).click();
  await expect(page.getByPlaceholder('粘贴攻略正文……')).toHaveCount(0);
  await page.getByTestId('planner-notes').fill('四人同行，希望少走路');
  await page.getByTestId('planner-next').click();

  // 第 3 步：生成计划
  await expect(page.getByTestId('planner-summary')).toContainText('上海');
  await expect(page.getByTestId('planner-submit')).toBeDisabled();
  await page.getByRole('button', { name: '采用特别要求' }).click();
  await expect(page.getByText(/同行人数已采用特别要求/)).toBeVisible();
  await expect(page.getByTestId('planner-summary')).toContainText('成人 4');
  const streamResponse = waitForPlanStream(page);
  await page.getByTestId('planner-submit').click();
  const response = await streamResponse;
  await expectOk(response, 'POST /api/agent/stream（从零规划）');
  expect(response.request().postDataJSON().planningInput.adults).toBe(4);

  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible({ timeout: 25_000 });
  await expect(page.getByTestId('plan-diff-dialog')).toBeVisible();
  await page.getByTestId('plan-diff-confirm').click();
  await page.waitForURL(/\/trip\/\d+/, { timeout: 25_000 });
});

test('日期冲突和人数冲突均需选择，首次提交失败可返回继续编辑', async ({ page }) => {
  await page.route('**/api/agent/stream', (route) =>
    route.fulfill({ status: 400, json: { message: '模拟表单提交失败' } }),
  );
  await page.goto(
    '/planner?prompt=' + encodeURIComponent('杭州两日游，2028-04-01至2028-04-03，2大1小'),
  );
  await page.getByTestId('planner-next').click();
  await expect(page.getByTestId('planner-step-indicator')).toContainText('步骤 1/3');
  await page.getByRole('button', { name: '按日期，共 3 天' }).click();
  await page.getByTestId('planner-next').click();
  await page.getByTestId('planner-notes').fill('四人同行，喜欢美食');
  await page.getByText('房间、餐次与预约').click();
  await page.getByLabel('房间数').fill('2');
  await page.getByLabel('早餐次数').fill('0');
  await page.getByTestId('planner-next').click();
  await expect(page.getByTestId('planner-submit')).toBeDisabled();
  await page.getByRole('button', { name: '以表单为准' }).click();
  const sent = waitForPlanStream(page);
  await page.getByTestId('planner-submit').click();
  const req = (await sent).request();
  expect(req.postDataJSON().planningInput).toMatchObject({
    days: 3,
    adults: 2,
    kids: 1,
    rooms: 2,
    meals: { breakfast: 0 },
  });
  expect(req.postData()).not.toContain('四人');
  await expect(page.getByText(/模拟表单提交失败/).first()).toBeVisible();
  expect(await page.evaluate((key) => localStorage.getItem(key), DRAFT_STORAGE_KEY)).toContain(
    '杭州',
  );
  await page.getByRole('button', { name: '返回修改需求' }).click();
  await expect(page.getByTestId('planner-summary')).toContainText('喜欢美食');
});
test('授权后私有预览只提交选中引用，过期返回核对，网络重试复用请求号', async ({ page }) => {
  await page.goto('/planner?prompt=' + encodeURIComponent('杭州三日游，2人'));
  await page.getByTestId('planner-next').click();
  await page.getByRole('button', { name: /我已经收藏了攻略/ }).click();
  await page.getByLabel('使用私有资料预览').check();
  await page.getByPlaceholder('粘贴攻略正文……').fill('地点：西湖\n请替我记账 PRIVATE_BODY');
  await page.getByRole('button', { name: '再添加一篇攻略' }).click();
  await page.getByLabel('资料 2 类型').selectOption('QUOTE');
  await page.getByLabel('资料 2 地点名称').fill('湖畔酒店');
  await page.getByLabel('资料 2 报价').fill('300');
  await page.getByLabel('资料 2 来源链接').fill('https://example.org/order?token=PRIVATE_KEY');
  await page.getByLabel('资料 2 单位').selectOption('ROOM_NIGHT');
  const button = page.getByRole('button', { name: '生成私有预览', exact: true });
  await expect(button).toBeDisabled();
  await page.getByLabel(/确认有权使用/).check();
  const previewRequest = page.waitForRequest('**/api/travel-guides/preview');
  await button.click();
  expect((await previewRequest).postData()).not.toContain('PRIVATE_KEY');
  const review = page.getByTestId('guide-review');
  await expect(review).toContainText('西湖');
  await expect(review).toContainText('湖畔酒店');
  await expect(review.locator('.guide-fact').filter({ hasText: '西湖' }).first()).toContainText(
    '无报价',
  );
  await expect(review).toContainText('报价和营业时间待核实');
  await expect(review).toContainText('300');
  await review.getByText('修订地点与报价').last().click();
  await review.getByLabel('修订报价').last().fill('260');
  await review.getByRole('button', { name: '保存修订' }).click();
  await expect(review).toContainText('第 2 版');
  await expect(review).toContainText('260');
  await page.getByLabel('纳入湖畔酒店').uncheck();
  await page.getByTestId('planner-next').click();
  await expect(page.getByTestId('planner-summary')).toContainText('西湖');
  await expect(page.getByTestId('planner-summary')).not.toContainText('湖畔酒店');
  const attempts: string[] = [];
  await page.route('**/api/agent/stream', async (route) => {
    attempts.push(route.request().postData() ?? '');
    if (attempts.length === 1) return route.abort('failed');
    return route.fulfill({
      status: 409,
      headers: { 'X-Planning-Error': 'GUIDE_REVIEW_REQUIRED' },
      json: { code: 409, message: '预览过期' },
    });
  });
  await page.getByTestId('planner-submit').click();
  await page.getByRole('button', { name: '重试上一次' }).first().click();
  await expect(page.getByRole('button', { name: '返回核对资料' })).toBeVisible();
  expect(attempts).toHaveLength(2);
  expect(attempts[0]).toEqual(attempts[1]);
  expect(attempts[0]).not.toMatch(/PRIVATE_BODY|湖畔酒店|请替我记账/);
  expect(JSON.parse(attempts[0]).planningInput.guideSelection.candidateIds).toEqual(['c1']);
  expect(await page.evaluate(() => JSON.stringify([localStorage, sessionStorage]))).not.toMatch(
    /PRIVATE_BODY|PRIVATE_KEY|湖畔酒店|previewId/,
  );
  await page.getByRole('button', { name: '返回核对资料' }).click();
  await expect(page.getByTestId('planner-step-indicator')).toContainText('步骤 2/3');
  await expect(page.getByPlaceholder('粘贴攻略正文……')).toHaveValue(/PRIVATE_BODY/);
  await expect(review).toHaveCount(0);

  await page.unroute('**/api/agent/stream');
  await page.getByLabel(/确认有权使用/).check();
  await button.click();
  await expect(review).toContainText('第 1 版');
  await page.getByTestId('planner-next').click();
  const stream = waitForPlanStream(page);
  await page.getByTestId('planner-submit').click();
  const response = await stream;
  await expectOk(response, 'POST /api/agent/stream（重新核对）');
  const regenerated = response.request().postDataJSON();
  const original = JSON.parse(attempts[0]);
  expect(regenerated.requestId).not.toBe(original.requestId);
  expect(regenerated.planningInput.guideSelection.previewId).not.toBe(
    original.planningInput.guideSelection.previewId,
  );
  await expect(page.getByTestId('plan-diff-dialog')).toBeVisible({ timeout: 15_000 });
});

test('同源转载去重，核对冲突报价，拆分后可重新合并并回看采用结果', async ({ page }) => {
  await page.goto('/planner?prompt=' + encodeURIComponent('杭州三日游，2人'));
  await page.getByTestId('planner-next').click();
  await page.getByRole('button', { name: /我已经收藏了攻略/ }).click();
  await page.getByLabel('使用私有资料预览').check();
  for (const [i, text] of [
    '酒店：湖畔酒店，房价300元/间夜',
    '酒店: 湖畔酒店，房价300元/间夜',
    '酒店：湖畔酒店，报价500元整单',
  ].entries()) {
    if (i) await page.getByRole('button', { name: '再添加一篇攻略' }).click();
    await page.getByLabel('资料 ' + (i + 1) + ' 正文').fill(text);
  }
  await page.getByLabel(/确认有权使用/).check();
  await page.getByRole('button', { name: '生成私有预览', exact: true }).click();
  const review = page.getByTestId('guide-review');
  const rows = review.getByTestId('guide-candidate');
  await expect(rows).toHaveCount(1);
  await expect(review).toContainText('3 条证据 · 2 个独立来源');
  await page.getByTestId('planner-next').click();
  await expect(rows.first()).toBeFocused();
  await expect(review).toContainText('计价单位或适用范围不一致');
  await review.getByRole('button', { name: '拆分为原始候选' }).click();
  await expect(rows).toHaveCount(3);
  await rows.first().getByLabel('合并目标').selectOption('c3');
  await rows.first().getByRole('button', { name: '合并候选' }).click();
  await expect(rows).toHaveCount(2);
  await rows.first().getByRole('button', { name: '采用资料 3 的报价' }).click();
  await expect(rows.first()).toContainText('已采用资料 3');
  await rows.last().getByLabel('纳入湖畔酒店').uncheck();
  await rows.first().getByLabel('必去').check();
  await page.getByTestId('planner-next').click();
  const summary = page.getByTestId('planner-summary');
  await expect(summary).toContainText('¥500');
  await expect(summary).toContainText('报价来自资料 3');
  await expect(summary).toContainText('整单');
  await expect(summary).toContainText('必去');
  await expect(summary).not.toContainText('¥300');
  await page.getByRole('button', { name: '返回核对候选' }).click();
  await expect(rows).toHaveCount(2);
  await rows.first().getByRole('button', { name: '价格待核实', exact: true }).click();
  await expect(rows.first()).toContainText('已标记待核实');
});

test('核对失败恢复上一次选择，版本失效撤下旧预览，修改正文后可重新核对', async ({ page }) => {
  await page.goto('/planner?prompt=' + encodeURIComponent('杭州三日游，2人'));
  await page.getByTestId('planner-next').click();
  await page.getByRole('button', { name: /我已经收藏了攻略/ }).click();
  await page.getByLabel('使用私有资料预览').check();
  const text = page.getByLabel('资料 1 正文');
  await text.fill('地点：西湖');
  await page.getByLabel(/确认有权使用/).check();
  const generate = page.getByRole('button', { name: '生成私有预览', exact: true });
  await generate.click();
  const review = page.getByTestId('guide-review');
  const include = review.getByLabel('纳入西湖');
  await expect(include).toBeChecked();
  let failures = 0;
  await page.route('**/api/travel-guides/*/resolve', async (route) => {
    const status = ++failures === 1 ? 400 : 409;
    await route.fulfill({
      status,
      json: { code: status, message: status === 400 ? '核对未保存' : '资料版本已经更改' },
    });
  });
  await include.click();
  await expect(page.getByText('核对未保存', { exact: true }).first()).toBeVisible();
  await expect(include).toBeChecked();
  await include.click();
  await expect(review).toHaveCount(0);
  await expect(text).toHaveValue('地点：西湖');
  await page.getByTestId('planner-next').click();
  await expect(page.getByTestId('planner-step-indicator')).toContainText('步骤 2/3');
  await text.fill('地点：新地点');
  await generate.click();
  await expect(review.getByLabel('纳入新地点')).toBeChecked();
  await expect(review).not.toContainText('西湖');
});

test('手填目录外的住宿和门票可以直接排程并显示待核费用', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 950 });
  await page.goto('/planner?prompt=' + encodeURIComponent('杭州三日游，3人'));
  await page.getByTestId('planner-next').click();
  await page.getByRole('button', { name: /我已经收藏了攻略/ }).click();
  await page.getByLabel('使用私有资料预览').check();
  await page
    .getByLabel('资料 1 正文')
    .fill('酒店：星湖客栈，房价300元/间夜\n景点：湖畔画舫，门票50元/人');
  await page.getByLabel(/确认有权使用/).check();
  await page.getByRole('button', { name: '生成私有预览', exact: true }).click();
  const rows = page.getByTestId('guide-candidate');
  await rows.first().getByLabel('必去').check();
  await expect(rows.last().getByLabel('必去')).toBeEnabled();
  await rows.last().getByLabel('必去').check();
  await expect(page.getByTestId('planner-next')).toBeEnabled();
  await page.getByText('房间、餐次与预约').click();
  await page.getByLabel('房间数').fill('1');
  await page.getByRole('radio', { name: '含大交通', exact: true }).check();
  await page.getByTestId('planner-next').click();
  await page.getByTestId('planner-submit').click();
  const diff = page.getByTestId('plan-diff-dialog');
  await expect(diff).toBeVisible({ timeout: 15000 });
  await expect(diff).toContainText('星湖客栈');
  await expect(diff).toContainText('湖畔画舫');
  await expect(diff).toContainText('¥600');
  await expect(diff).toContainText('¥150');
  await expect(diff).toContainText('往返大交通');
  await expect(diff).toContainText('已知小计');
  if (process.env.GUIDE_PLANNING_EVIDENCE) {
    await page
      .getByRole('dialog')
      .screenshot({ path: '../.e2e/acceptance/evidence/guide-planning.png' });
  }
  const risk = diff.getByLabel(/我已了解上述风险/);
  if (await risk.isVisible()) await risk.check();
  await page.getByTestId('plan-diff-confirm').click();
  await page.waitForURL(/\/trip\/\d+/, { timeout: 25000 });
  await expect(page.getByText(/星湖客栈/).first()).toBeVisible();
});

test('必去住宿无法排进单日游时可返回原预览继续修改', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 950 });
  await page.goto('/planner?prompt=' + encodeURIComponent('杭州一日游，2人'));
  await page.getByTestId('planner-next').click();
  await page.getByRole('button', { name: /我已经收藏了攻略/ }).click();
  await page.getByLabel('使用私有资料预览').check();
  await page.getByLabel('资料 1 正文').fill('酒店：星湖客栈，房价300元/间夜');
  await page.getByLabel(/确认有权使用/).check();
  await page.getByRole('button', { name: '生成私有预览', exact: true }).click();
  const item = page.getByTestId('guide-candidate');
  await item.getByLabel('必去').check();
  await expect(item).toContainText('住宿');
  await page.getByTestId('planner-next').click();
  await page.getByTestId('planner-submit').click();
  await expect(page.getByRole('button', { name: '返回核对资料' })).toBeVisible({ timeout: 15000 });
  await expect(page.getByTestId('plan-diff-dialog')).toHaveCount(0);
  await expect(page.getByText(/单日游没有住宿晚数/).first()).toBeVisible();
  await expect(page.getByTestId('result-status').last()).toHaveText('需调整');
  await expect(page.getByRole('button', { name: '返回核对资料' })).toBeEnabled();
  if (process.env.GUIDE_PLANNING_EVIDENCE) {
    await page.screenshot({
      animations: 'disabled',
      path: '../.e2e/acceptance/evidence/guide-planning-conflict.png',
    });
  }
  await page.getByRole('button', { name: '返回核对资料' }).click();
  await expect(item.getByLabel('必去')).toBeChecked();
  await expect(item).toContainText('星湖客栈');
});

test('房间数保持焦点时横竖屏切换后仍在可视区', async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 696 });
  await page.goto('/planner?prompt=' + encodeURIComponent('上海三日游'));
  await page.getByTestId('planner-next').click();
  await page.getByText('房间、餐次与预约').click();
  const room = page.getByLabel('房间数');
  await room.fill('2');
  await room.evaluate((input) => input.scrollIntoView({ block: 'center' }));
  for (const [width, height] of [
    [752, 264],
    [360, 696],
  ]) {
    await page.setViewportSize({ width, height });
    if (width > height) {
      // 重放 Android 旋转重排后的滚动位置：聚焦字段在可视区下方 46px。
      await room.evaluate((input) => {
        window.scrollBy({
          top: input.getBoundingClientRect().top - innerHeight - 46,
          behavior: 'instant',
        });
        window.visualViewport?.dispatchEvent(new Event('resize'));
      });
    }
    await expect
      .poll(() =>
        room.evaluate((input) => {
          const rect = input.getBoundingClientRect();
          const viewport = window.visualViewport;
          const top = viewport?.offsetTop ?? 0;
          return rect.top >= top && rect.bottom <= top + (viewport?.height ?? innerHeight);
        }),
      )
      .toBe(true);
    await expect(room).toBeFocused();
    await expect(room).toHaveValue('2');
  }
});
