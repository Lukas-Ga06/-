// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import { App } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import Expenses from './index';
import type { ExpenseOverview } from '../../types/expense';

const api = vi.hoisted(() => ({
  getExpenseOverview: vi.fn(),
  listTrips: vi.fn(),
  getBudgetExecution: vi.fn(),
  getCategoryBudgets: vi.fn(),
  updateTripBudget: vi.fn(),
  putCategoryBudgets: vi.fn(),
  getExpensesPage: vi.fn(),
}));

vi.mock('../../api/expense', () => ({
  getExpenseOverview: api.getExpenseOverview,
  getExpensesPage: api.getExpensesPage,
  addExpense: vi.fn(),
  updateExpense: vi.fn(),
  deleteExpense: vi.fn(),
}));
vi.mock('../../api/trip', () => ({
  listTrips: api.listTrips,
  getBudgetExecution: api.getBudgetExecution,
  getCategoryBudgets: api.getCategoryBudgets,
  updateTripBudget: api.updateTripBudget,
  putCategoryBudgets: api.putCategoryBudgets,
}));

// 壳层不是本用例的被测对象
vi.mock('../../components/AppShell', () => ({
  default: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
}));

// 记账面板自带 echarts canvas：页面级测试只验证装配关系，明细交互由组件测试覆盖
vi.mock('../../components/ExpensePanel', () => ({
  default: ({ tripId }: { tripId: number }) => (
    <div data-testid="expense-panel">消费明细与记一笔 #{tripId}</div>
  ),
}));

beforeEach(() => {
  api.getExpenseOverview.mockResolvedValue(overview({ count: 0, recent: [], byTrip: [] }));
  api.listTrips.mockResolvedValue([]);
  api.getExpensesPage.mockResolvedValue({ items: [], pagination: null });
  api.getBudgetExecution.mockResolvedValue(null);
  api.getCategoryBudgets.mockResolvedValue([]);
});

afterEach(() => {
  cleanup();
  Object.values(api).forEach((fn) => fn.mockReset());
});

/** antd 会在两个汉字之间插入空格（「重 试」），可访问名称匹配要容忍它 */
const RETRY = /重\s*试/;

function overview(patch: Partial<ExpenseOverview> = {}): ExpenseOverview {
  return {
    totalSpent: 45,
    monthSpent: 45,
    count: 1,
    byPaymentMethod: { 微信支付: 45 },
    byCategory: { 餐饮: 45 },
    byTrip: [{ tripId: 1, tripName: '杭州行', total: 45 }],
    recent: [
      {
        id: 1,
        tripId: 1,
        tripName: '杭州行',
        category: '餐饮',
        amount: 45,
        note: '午餐',
        paymentMethod: '微信支付',
        spentAt: '2026-11-27',
      },
    ],
    ...patch,
  };
}

function renderPage() {
  return render(
    <MemoryRouter>
      <App>
        <Expenses />
      </App>
    </MemoryRouter>,
  );
}

describe('Expenses · 状态语义（P1-E）', () => {
  it('加载失败显示错误与重试，不伪装成空账本', async () => {
    api.getExpenseOverview.mockRejectedValue(new Error('接口 500'));

    renderPage();

    expect(await screen.findByText('支出记录加载失败')).toBeTruthy();
    expect(screen.getByText('接口 500')).toBeTruthy();
    expect(screen.getByRole('button', { name: RETRY })).toBeTruthy();
    expect(screen.queryByText('还没有支出记录')).toBeNull();
  });

  it('真的没有记录时才显示空状态', async () => {
    api.getExpenseOverview.mockResolvedValue(overview({ count: 0, recent: [], byTrip: [] }));

    renderPage();

    expect(await screen.findByText('还没有支出记录')).toBeTruthy();
    expect(screen.queryByText('支出记录加载失败')).toBeNull();
  });

  it('失败后点重试能恢复概览', async () => {
    api.getExpenseOverview
      .mockRejectedValueOnce(new Error('接口 500'))
      .mockResolvedValueOnce(overview());

    renderPage();

    expect(await screen.findByText('支出记录加载失败')).toBeTruthy();
    screen.getByRole('button', { name: RETRY }).click();

    expect(await screen.findByText('1 条记录')).toBeTruthy();
    expect(screen.queryByText('支出记录加载失败')).toBeNull();
  });

  it('选中行程后可以编辑总预算/分类预算，并提示 80% 阈值', async () => {
    api.getExpenseOverview.mockResolvedValue(overview());
    api.listTrips.mockResolvedValue([{ id: 1, name: '杭州行', destination: '杭州' }]);
    api.getBudgetExecution.mockResolvedValue({
      tripId: 1,
      tripName: '杭州行',
      budget: 1000,
      planned: 500,
      actual: 850,
      remaining: 150,
      variance: 350,
      executionRate: 0.85,
      overBudget: false,
      planOverBudget: false,
      categories: [
        { category: '餐饮', budget: 200, planned: 100, actual: 180 },
        { category: '交通', budget: 100, planned: 50, actual: 110 },
      ],
      daily: [],
    });
    api.getCategoryBudgets.mockResolvedValue([
      { category: '餐饮', amount: 200 },
      { category: '交通', amount: 100 },
    ]);
    api.getExpensesPage.mockResolvedValue({ items: [], pagination: null });

    renderPage();

    expect(await screen.findByText('预算设置')).toBeTruthy();
    expect(await screen.findByText(/总预算已使用 85%/)).toBeTruthy();
    expect(await screen.findByText(/分类预算接近上限/)).toBeTruthy();
    expect(screen.getByText('分类预算')).toBeTruthy();
    expect(screen.getByText('消费明细与记一笔')).toBeTruthy();
  });
});
