import { useEffect, useMemo, useState } from 'react';
import { Alert, App, Button, InputNumber, Select } from 'antd';
import { SaveOutlined, WalletOutlined } from '@ant-design/icons';
import { useNavigate, useSearchParams } from 'react-router-dom';
import AppShell from '../../components/AppShell';
import CountUp from '../../components/CountUp';
import ExpensePanel from '../../components/ExpensePanel';
import Skeleton from '../../components/Skeleton';
import RunStatus from '../../components/RunStatus';
import { getExpenseOverview } from '../../api/expense';
import {
  getBudgetExecution,
  getCategoryBudgets,
  listTrips,
  putCategoryBudgets,
  updateTripBudget,
} from '../../api/trip';
import {
  CATEGORY_COLORS,
  EXPENSE_CATEGORIES,
  PAYMENT_COLORS,
  PAYMENT_METHODS,
  type BudgetExecution,
  type CategoryBudgetSetting,
  type ExpenseOverview,
} from '../../types/expense';
import type { Trip } from '../../types/trip';

/** 记账模块：跨行程支出总览 */
export default function Expenses() {
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const { message } = App.useApp();
  /** 首页快捷入口：?action=new 直接聚焦记一笔；?tripId= 指定要编辑的行程 */
  const actionNew = params.get('action') === 'new';
  const requestedTripId = Number(params.get('tripId'));
  const [overview, setOverview] = useState<ExpenseOverview | null>(null);
  const [loading, setLoading] = useState(true);
  /** 加载失败与「确实没有支出」必须分开：此前 catch 里置 null，会把接口故障显示成空账本 */
  const [error, setError] = useState<string | null>(null);

  // P0-3：预算账单页顶部按行程编辑总预算与分类预算
  const [trips, setTrips] = useState<Trip[]>([]);
  const [selectedTripId, setSelectedTripId] = useState<number | null>(null);
  const [execution, setExecution] = useState<BudgetExecution | null>(null);
  const [categorySettings, setCategorySettings] = useState<CategoryBudgetSetting[]>([]);
  const [totalBudget, setTotalBudget] = useState<number | null>(null);
  const [savingTotal, setSavingTotal] = useState(false);
  const [savingCategories, setSavingCategories] = useState(false);

  useEffect(() => {
    let cancelled = false;
    listTrips()
      .then((list) => {
        if (cancelled) return;
        setTrips(list);
        setSelectedTripId((current) => {
          if (current != null) return current;
          if (Number.isFinite(requestedTripId) && requestedTripId > 0) {
            return list.some((trip) => trip.id === requestedTripId) ? requestedTripId : null;
          }
          return list[0]?.id ?? null;
        });
      })
      .catch(() => {
        // 预算编辑是增强区：行程列表失败不阻塞下方跨行程支出总览
      });
    return () => {
      cancelled = true;
    };
  }, [requestedTripId]);

  useEffect(() => {
    if (!selectedTripId) return;
    let cancelled = false;
    Promise.all([getBudgetExecution(selectedTripId), getCategoryBudgets(selectedTripId)])
      .then(([nextExecution, nextSettings]) => {
        if (cancelled) return;
        setExecution(nextExecution);
        setCategorySettings(nextSettings);
        setTotalBudget(nextExecution.budget);
      })
      .catch((e: unknown) => {
        if (!cancelled) {
          message.error(e instanceof Error ? e.message : '预算数据加载失败');
        }
      });
    return () => {
      cancelled = true;
    };
  }, [selectedTripId, message]);

  const categoryRows = useMemo(
    () =>
      EXPENSE_CATEGORIES.map((category) => ({
        category,
        amount: categorySettings.find((item) => item.category === category)?.amount ?? 0,
      })),
    [categorySettings],
  );

  const updateCategoryAmount = (category: string, amount: number | null) => {
    setCategorySettings((current) =>
      current.map((item) => (item.category === category ? { ...item, amount: amount ?? 0 } : item)),
    );
  };

  const saveTotalBudget = async () => {
    if (!selectedTripId) return;
    setSavingTotal(true);
    try {
      setExecution(await updateTripBudget(selectedTripId, totalBudget));
      message.success('总预算已保存');
    } catch (e: unknown) {
      message.error(e instanceof Error ? e.message : '总预算保存失败');
    } finally {
      setSavingTotal(false);
    }
  };

  const saveCategoryBudgets = async () => {
    if (!selectedTripId) return;
    setSavingCategories(true);
    try {
      setCategorySettings(await putCategoryBudgets(selectedTripId, categorySettings));
      setExecution(await getBudgetExecution(selectedTripId));
      message.success('分类预算已保存');
    } catch (e: unknown) {
      message.error(e instanceof Error ? e.message : '分类预算保存失败');
    } finally {
      setSavingCategories(false);
    }
  };

  const overCategoryBudgets = (execution?.categories ?? []).filter(
    (item) => (item.budget ?? 0) > 0 && item.actual > (item.budget ?? 0),
  );
  /** 80% 是「接近上限」提示，与 100% 超支分开：两者都存在时只显示更严重的超支 */
  const usedPercent =
    execution?.executionRate == null ? null : Math.round(execution.executionRate * 100);
  const nearCategoryBudgets = (execution?.categories ?? []).filter(
    (item) =>
      (item.budget ?? 0) > 0 &&
      item.actual >= (item.budget ?? 0) * 0.8 &&
      item.actual <= (item.budget ?? 0),
  );

  /** 只做请求与结果落盘：effect 体内不同步 setState（取数写法与 Travel/Reviews 一致） */
  const fetchOverview = () =>
    getExpenseOverview()
      .then((data) => {
        setOverview(data);
        setError(null);
      })
      .catch((e: any) => setError(e?.message || '支出记录加载失败'))
      .finally(() => setLoading(false));

  useEffect(() => {
    void fetchOverview();
  }, []);

  const retry = () => {
    setLoading(true);
    setError(null);
    void fetchOverview();
  };

  const payTotal = overview
    ? Object.values(overview.byPaymentMethod).reduce((s, v) => s + v, 0)
    : 0;

  return (
    <AppShell active="expenses">
      <div className="dash-wrap">
        <div className="dash-greeting">
          <div>
            <h1>
              <WalletOutlined aria-hidden="true" className="page-title-icon" /> 预算账单
            </h1>
            <div className="dg-date">
              跨行程实际支出与支付渠道统计 ·
              进入行程可在「记账」面板记录明细，也可以对助理说「记一笔午餐 45 元」
            </div>
          </div>
        </div>

        {trips.length > 0 && (
          <div className="dash-card" style={{ padding: 18, marginBottom: 16 }}>
            <div className="dc-head">
              <b>预算设置</b>
              <Select
                size="small"
                style={{ minWidth: 220 }}
                value={selectedTripId}
                onChange={(value) => setSelectedTripId(value)}
                options={trips.map((trip) => ({
                  value: trip.id,
                  label: trip.name || trip.destination || `行程 #${trip.id}`,
                }))}
              />
            </div>

            {execution?.overBudget && (
              <Alert
                type="error"
                showIcon
                style={{ marginTop: 10 }}
                message={`已超总预算 ¥${(execution.actual - (execution.budget ?? 0)).toFixed(2)}`}
              />
            )}
            {!execution?.overBudget && execution?.planOverBudget && (
              <Alert
                type="warning"
                showIcon
                style={{ marginTop: 10 }}
                message="计划成本已超过总预算，建议调整行程或预算"
              />
            )}
            {overCategoryBudgets.length > 0 && (
              <Alert
                type="warning"
                showIcon
                style={{ marginTop: 10 }}
                message={`分类超支：${overCategoryBudgets
                  .map(
                    (item) =>
                      `${item.category} ¥${item.actual.toFixed(2)} / ¥${(item.budget ?? 0).toFixed(2)}`,
                  )
                  .join('；')}`}
              />
            )}

            {nearCategoryBudgets.length > 0 && (
              <Alert
                type="warning"
                showIcon
                style={{ marginTop: 10 }}
                message={`分类预算接近上限：${nearCategoryBudgets
                  .map(
                    (item) =>
                      `${item.category} 已用 ${Math.round((item.actual / (item.budget ?? 1)) * 100)}%`,
                  )
                  .join('；')}`}
              />
            )}
            {usedPercent != null && usedPercent >= 80 && !execution?.overBudget && (
              <Alert
                type="warning"
                showIcon
                style={{ marginTop: 10 }}
                message={`总预算已使用 ${usedPercent}%，注意控制后续支出`}
              />
            )}

            <div
              style={{
                display: 'grid',
                gridTemplateColumns: 'repeat(auto-fit, minmax(190px, 1fr))',
                gap: 12,
                marginTop: 14,
              }}
            >
              <div>
                <div style={{ fontSize: 12, color: 'var(--text-3)', marginBottom: 6 }}>总预算</div>
                <div style={{ display: 'flex', gap: 8 }}>
                  <InputNumber
                    min={0}
                    precision={2}
                    style={{ flex: 1 }}
                    value={totalBudget}
                    placeholder="未设置"
                    onChange={(value) => setTotalBudget(value)}
                  />
                  <Button
                    icon={<SaveOutlined />}
                    loading={savingTotal}
                    onClick={() => void saveTotalBudget()}
                  >
                    保存
                  </Button>
                </div>
              </div>
              <div>
                <div style={{ fontSize: 12, color: 'var(--text-3)' }}>计划成本</div>
                <b>¥{(execution?.planned ?? 0).toFixed(2)}</b>
              </div>
              <div>
                <div style={{ fontSize: 12, color: 'var(--text-3)' }}>实际支出</div>
                <b>¥{(execution?.actual ?? 0).toFixed(2)}</b>
              </div>
              <div>
                <div style={{ fontSize: 12, color: 'var(--text-3)' }}>剩余</div>
                <b>
                  {execution?.remaining == null
                    ? '未设置预算'
                    : `¥${execution.remaining.toFixed(2)}`}
                </b>
              </div>
            </div>

            <div style={{ marginTop: 16 }}>
              <div className="dc-head">
                <b>分类预算</b>
                <Button
                  size="small"
                  icon={<SaveOutlined />}
                  loading={savingCategories}
                  onClick={() => void saveCategoryBudgets()}
                >
                  保存分类预算
                </Button>
              </div>
              <div
                style={{
                  display: 'grid',
                  gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))',
                  gap: 10,
                  marginTop: 8,
                }}
              >
                {categoryRows.map((row) => (
                  <label
                    key={row.category}
                    style={{ display: 'flex', flexDirection: 'column', gap: 4 }}
                  >
                    <span style={{ fontSize: 12, color: 'var(--text-3)' }}>{row.category}</span>
                    <InputNumber
                      min={0}
                      precision={2}
                      value={row.amount}
                      style={{ width: '100%' }}
                      onChange={(value) => updateCategoryAmount(row.category, value)}
                    />
                  </label>
                ))}
              </div>
            </div>
          </div>
        )}

        {selectedTripId != null && (
          <div className="dash-card" style={{ padding: 18, marginBottom: 16 }}>
            <div className="dc-head">
              <b>消费明细与记一笔</b>
              <Button type="link" size="small" onClick={() => navigate(`/trip/${selectedTripId}`)}>
                打开行程
              </Button>
            </div>
            <ExpensePanel
              tripId={selectedTripId}
              budget={execution?.budget ?? null}
              planned={execution?.planned ?? 0}
              autoFocusAmount={actionNew}
            />
          </div>
        )}

        {loading ? (
          <div className="dash-grid">
            <div className="dash-card" style={{ padding: 18 }}>
              <Skeleton.Paragraph lines={4} />
            </div>
            <div className="dash-card" style={{ padding: 18 }}>
              <Skeleton.Paragraph lines={4} />
            </div>
          </div>
        ) : error ? (
          <div className="run-state-block run-state-block--danger" role="alert">
            <RunStatus
              status="failed"
              text="支出记录加载失败"
              detail={error}
              testId="expenses-error"
              actions={[{ label: '重试', onClick: retry }]}
            />
          </div>
        ) : !overview || overview.count === 0 ? (
          <div className="empty-trips">
            <RunStatus
              status="empty"
              text="还没有支出记录"
              detail="进入行程，在「记账」面板记一笔；也可以对助理说「记一笔午餐 45 元」。"
              testId="expenses-empty"
            />
          </div>
        ) : (
          <>
            <div className="dash-grid">
              <div className="dash-card stagger-item" style={{ animationDelay: '0s' }}>
                <div className="dc-head">
                  <b>支出概览</b>
                  <span style={{ fontSize: 12, color: 'var(--ink-3)' }}>
                    {overview.count} 条记录
                  </span>
                </div>
                <div className="exp-stats">
                  <div className="exp-stat">
                    <div className="exp-num">
                      <CountUp value={overview.totalSpent} prefix="¥" duration={1000} />
                    </div>
                    <div className="exp-label">累计支出</div>
                  </div>
                  <div className="exp-stat">
                    <div className="exp-num green">
                      <CountUp value={overview.monthSpent} prefix="¥" duration={1000} />
                    </div>
                    <div className="exp-label">本月</div>
                  </div>
                </div>
                <div className="exp-sub">支付渠道分布</div>
                {PAYMENT_METHODS.map((p) => {
                  const amount = overview.byPaymentMethod?.[p] ?? 0;
                  const pct = payTotal > 0 ? (amount / payTotal) * 100 : 0;
                  return (
                    <div className="pay-row" key={p}>
                      <span className="pay-name" style={{ color: PAYMENT_COLORS[p] }}>
                        {p}
                      </span>
                      <span className="pay-track">
                        <span
                          className="pay-fill"
                          style={{ width: `${pct}%`, background: PAYMENT_COLORS[p] }}
                        />
                      </span>
                      <span className="pay-amount">
                        <CountUp value={amount} prefix="¥" duration={600} />
                      </span>
                    </div>
                  );
                })}
              </div>

              <div className="dash-card stagger-item" style={{ animationDelay: '0.06s' }}>
                <div className="dc-head">
                  <b>按行程</b>
                </div>
                {overview.byTrip.map((t) => (
                  <div
                    key={t.tripId}
                    className="recent-expense-row"
                    style={{ padding: '8px 4px', cursor: t.tripId > 0 ? 'pointer' : 'default' }}
                    // tripId = 0 表示行程已被删除的遗留账单分组，没有可跳转的行程页
                    onClick={() => t.tripId > 0 && navigate(`/trip/${t.tripId}`)}
                  >
                    <span
                      style={{
                        width: 30,
                        height: 30,
                        borderRadius: 9,
                        background: 'var(--grad-primary)',
                        color: '#fff',
                        display: 'grid',
                        placeItems: 'center',
                        fontSize: 13,
                        fontWeight: 700,
                        flexShrink: 0,
                      }}
                    >
                      {(t.tripName || '旅')[0]}
                    </span>
                    <span style={{ flex: 1, fontSize: 13, fontWeight: 600 }}>{t.tripName}</span>
                    <span style={{ fontWeight: 700 }}>¥{t.total.toFixed(0)}</span>
                  </div>
                ))}
              </div>
            </div>

            <div className="section-head">
              <h3>最近记录</h3>
            </div>
            <div className="inset-list fade-up">
              {overview.recent.map((r, i) => (
                <div
                  className="trip-row stagger-item"
                  style={{ animationDelay: `${Math.min(i * 0.04, 0.4)}s` }}
                  key={r.id}
                  onClick={() => navigate(`/trip/${r.tripId}`)}
                >
                  <div
                    className="tr-icon"
                    style={{ background: CATEGORY_COLORS[r.category] ?? '#8e8e93', fontSize: 14 }}
                  >
                    {r.category[0]}
                  </div>
                  <div className="tr-main">
                    <div className="tr-title" style={{ fontWeight: 500, fontSize: 13.5 }}>
                      {r.note || r.category}
                    </div>
                    <div className="tr-sub">
                      {r.tripName ?? ''} · {r.spentAt}
                      {r.paymentMethod ? ` · ${r.paymentMethod}` : ''}
                    </div>
                  </div>
                  <div className="tr-right">
                    <span className="tr-budget">
                      <CountUp value={r.amount} prefix="¥" duration={500} />
                    </span>
                    <span className="tr-chevron">›</span>
                  </div>
                </div>
              ))}
            </div>
          </>
        )}
      </div>
    </AppShell>
  );
}
