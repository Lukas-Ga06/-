// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import PlanDiff from './index';
import type { AgentResult } from '../../types/agent';
import type { TransportCompareResult } from '../../types/transport';
import type { AlmanacInfo } from '../../types/almanac';

afterEach(cleanup);

function result(patch: Partial<AgentResult> = {}): AgentResult {
  return {
    status: 'NEED_CONFIRMATION',
    planId: 'plan-1',
    message: '已生成方案，请确认',
    confirmation: {
      planId: 'plan-1',
      summary: '将新增 2 个景点、替换 1 家酒店',
      riskLevel: 'MEDIUM',
    },
    diff: {
      changes: [
        { type: 'ADD', title: '豫园', cost: 40, dayIndex: 1 },
        { type: 'REMOVE', title: '某连锁酒店', dayIndex: 2 },
      ],
      budgetBefore: 2800,
      budgetAfter: 3200,
    },
    ...patch,
  };
}

describe('PlanDiff · V2.2 warnings 与内容指纹', () => {
  it('渲染 warnings 列表（⚠ 前缀）', async () => {
    render(
      <PlanDiff
        open
        result={result({ warnings: ['雨天的户外项目建议备选', '预算已接近上限'] })}
        onConfirm={() => {}}
        onCancel={() => {}}
      />,
    );

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    expect(screen.getByText('雨天的户外项目建议备选')).toBeTruthy();
    expect(screen.getByText('预算已接近上限')).toBeTruthy();
    expect(screen.getAllByText('⚠').length).toBeGreaterThanOrEqual(2);
  });

  it('contentHash 显示为前 8 + 后 8 位的指纹徽标，并说明绑定语义', async () => {
    const hash = '11223344556677889900aabbccddeeff0011223344556677aabbccdd99887766';
    render(
      <PlanDiff
        open
        result={result({
          confirmation: {
            planId: 'plan-1',
            summary: '将新增 2 项',
            riskLevel: 'LOW',
            contentHash: hash,
          },
        })}
        onConfirm={() => {}}
        onCancel={() => {}}
      />,
    );

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    expect(screen.getByText('内容指纹')).toBeTruthy();
    expect(screen.getByText('11223344…99887766')).toBeTruthy();
    expect(screen.getByText('确认将绑定此方案内容')).toBeTruthy();
    // 完整指纹不进可见 DOM（只在 title 提示里）
    expect(screen.queryByText(hash)).toBeNull();
  });

  it('没有 warnings / contentHash 时不渲染对应区块（兼容旧后端）', async () => {
    render(<PlanDiff open result={result()} onConfirm={() => {}} onCancel={() => {}} />);

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    expect(screen.queryByTestId('plan-diff-warnings')).toBeNull();
    expect(screen.queryByTestId('plan-diff-fingerprint')).toBeNull();
  });

  it('既有 testid 契约不变：dialog 容器与确认按钮', async () => {
    const onConfirm = vi.fn();
    render(<PlanDiff open result={result()} onConfirm={onConfirm} onCancel={() => {}} />);

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    const confirmBtn = screen.getByTestId('plan-diff-confirm');
    expect(confirmBtn).toBeTruthy();
    fireEvent.click(confirmBtn);
    expect(onConfirm).toHaveBeenCalledTimes(1);
  });
});

describe('PlanDiff · Batch 13 审核结论与风险接受', () => {
  /** 修不好 → blocked=true；issues 含 HIGH+MEDIUM，repairs 是自动修复动作 */
  function blockedResult(): AgentResult {
    return result({
      review: {
        passed: false,
        blocked: true,
        attempts: 2,
        issues: [
          {
            type: 'TRANSFER_TIME',
            severity: 'HIGH',
            message: 'Day 1「外滩」→「迪士尼」转场需 65 分钟，但只留了 10 分钟',
          },
          { type: 'TIME_CONFLICT', severity: 'MEDIUM', message: 'Day 2 午餐与酒店入住时间重叠' },
        ],
        repairs: ['Day 1 把「外滩」之后的安排整体后移 60 分钟', 'Day 2 把雨天户外景点换成室内景点'],
      },
      confirmation: {
        planId: 'plan-1',
        summary: '预算 1 元的行程风险较高',
        riskLevel: 'HIGH',
        requiresAcknowledgement: true,
      },
    });
  }

  it('渲染审核结论：问题逐条列出、重规划次数与动作、blocked 时顶部 error Alert', async () => {
    render(<PlanDiff open result={blockedResult()} onConfirm={() => {}} onCancel={() => {}} />);

    await waitFor(() => expect(screen.getByTestId('plan-review')).toBeTruthy());
    const issues = screen.getByTestId('plan-review-issues');
    expect(issues.textContent).toContain('转场需 65 分钟');
    expect(issues.textContent).toContain('午餐与酒店入住时间重叠');

    const review = screen.getByTestId('plan-review');
    expect(review.textContent).toContain('已自动重规划 2 次');
    expect(review.textContent).toContain('整体后移 60 分钟');
    expect(review.textContent).toContain('雨天户外景点换成室内景点');

    expect(screen.getByText('存在未解决的问题，需明确接受风险后才能提交')).toBeTruthy();
  });

  it('requiresAcknowledgement：未勾选时确认按钮 disabled，勾选后才回调 onConfirm(true)', async () => {
    const onConfirm = vi.fn();
    render(<PlanDiff open result={blockedResult()} onConfirm={onConfirm} onCancel={() => {}} />);

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    const confirmBtn = screen.getByTestId('plan-diff-confirm') as HTMLButtonElement;
    expect(confirmBtn.disabled).toBe(true);
    fireEvent.click(confirmBtn);
    expect(onConfirm).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('plan-diff-ack'));
    await waitFor(() => expect(confirmBtn.disabled).toBe(false));

    fireEvent.click(confirmBtn);
    expect(onConfirm).toHaveBeenCalledTimes(1);
    expect(onConfirm).toHaveBeenCalledWith(true);
  });

  it('P1：citations 展示知识依据（title / 版本 / 相似度 / snippet / source）', async () => {
    render(
      <PlanDiff
        open
        result={result({
          citations: [
            {
              documentId: 7,
              version: 3,
              chunkId: 12,
              score: 0.923,
              source: '个人知识库',
              title: '上海亲子两日游',
              snippet: '外滩傍晚人流较少，适合带娃散步。',
              label: '《上海亲子两日游》 v3',
            },
          ],
        })}
        onConfirm={() => {}}
        onCancel={() => {}}
      />,
    );

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    const list = screen.getByTestId('citation-list');
    expect(list.textContent).toContain('上海亲子两日游');
    expect(list.textContent).toContain('v3');
    expect(list.textContent).toContain('相似度 0.923');
    expect(list.textContent).toContain('外滩傍晚人流较少');
    expect(list.textContent).toContain('来源：个人知识库');
    expect(list.textContent).toContain('文档 #7');
  });

  it('P1：citations 为空数组时不渲染知识依据区块', async () => {
    render(
      <PlanDiff open result={result({ citations: [] })} onConfirm={() => {}} onCancel={() => {}} />,
    );

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    expect(screen.queryByTestId('citation-list')).toBeNull();
  });

  it('旧后端（无 review / requiresAcknowledgement）渲染零新增，确认仍回调 false', async () => {
    const onConfirm = vi.fn();
    render(<PlanDiff open result={result()} onConfirm={onConfirm} onCancel={() => {}} />);

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    expect(screen.queryByTestId('plan-review')).toBeNull();
    expect(screen.queryByTestId('plan-diff-ack')).toBeNull();

    const confirmBtn = screen.getByTestId('plan-diff-confirm') as HTMLButtonElement;
    expect(confirmBtn.disabled).toBe(false);
    fireEvent.click(confirmBtn);
    expect(onConfirm).toHaveBeenCalledWith(false);
  });
});

describe('PlanDiff · 交通对比（confirmation.transport）', () => {
  const transport: TransportCompareResult = {
    departure: '太原',
    destination: '北京',
    travelDate: '2026-12-20',
    passengers: 2,
    options: [
      {
        type: 'train',
        name: 'G602',
        fromStation: '太原南',
        toStation: '北京西',
        departTime: '08:00',
        arriveTime: '11:12',
        durationMinutes: 192,
        estimatedCost: 476,
        costDescription: '二等座 ¥238 × 2 人（余票：有）',
        dataSource: 'mcp-train12306',
        available: true,
      },
      {
        type: 'driving',
        name: '太原 → 北京 自驾',
        durationMinutes: 305,
        estimatedCost: 322.5,
        costDescription: '约 480 km；油费估算 ¥322.5；过路费不可用（高德未返回），合计不含过路费',
        dataSource: 'amap',
        available: true,
      },
    ],
    train: { provider: 'train', status: 'available', hint: null },
    driving: { provider: 'driving', status: 'unavailable', hint: '高德限流' },
    queriedAt: '2026-12-02T21:00:00Z',
  };

  it('默认折叠成一行摘要，展开后渲染完整对比卡与数据来源状态', async () => {
    render(
      <PlanDiff
        open
        result={result({
          confirmation: {
            planId: 'plan-1',
            summary: '将新增 2 个景点',
            riskLevel: 'MEDIUM',
            transport,
          },
        })}
        onConfirm={() => {}}
        onCancel={() => {}}
      />,
    );

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    const toggle = screen.getByTestId('plan-diff-transport-toggle');
    // 摘要先给出结论：不展开也能看到有对比、各是什么口径
    expect(toggle.textContent).toContain('太原 → 北京');
    expect(toggle.textContent).toContain('火车 1 趟');
    expect(toggle.textContent).toContain('自驾 5 小时 5 分');
    // 卡片默认不渲染：确认弹窗主体先给 diff 与预算（不把首屏挤掉）
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    expect(screen.queryByTestId('transport-compare-card')).toBeNull();

    fireEvent.click(toggle);
    expect(toggle.getAttribute('aria-expanded')).toBe('true');
    expect(screen.getByTestId('transport-compare-card')).toBeTruthy();
    expect(screen.getByText('G602')).toBeTruthy();
    expect(screen.getByText('已查询')).toBeTruthy();
    // provider 状态逐行展示：不可用的一侧给出后端原因，不显示成「零结果」
    expect(screen.getByText('不可用')).toBeTruthy();
    expect(screen.getByText('高德限流')).toBeTruthy();
  });

  it('没有交通对比时弹窗结构不变（旧后端 / 未给出发地）', async () => {
    render(<PlanDiff open result={result()} onConfirm={() => {}} onCancel={() => {}} />);

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    expect(screen.queryByTestId('plan-diff-transport')).toBeNull();
    expect(screen.queryByTestId('transport-compare-card')).toBeNull();
  });
});

describe('PlanDiff · 黄历（confirmation.almanac）', () => {
  const DISCLAIMER = '黄历仅作传统文化参考，不构成交通、天气或安全判断依据。';
  const almanac: AlmanacInfo = {
    solarDate: '2026-12-20',
    lunarDate: '二〇二六年十一月十二',
    ganzhi: '丙午年 庚子月 戊辰日',
    suitable: ['祭祀', '出行'],
    unsuitable: ['开市'],
    travelAdvice: '宜出行',
    source: 'lunar-java（本地计算）',
    disclaimer: DISCLAIMER,
  };

  it('确认弹窗渲染黄历卡，日期、词条与免责提示原样展示', async () => {
    render(
      <PlanDiff
        open
        result={result({
          confirmation: {
            planId: 'plan-1',
            summary: '将新增 2 个景点',
            riskLevel: 'LOW',
            almanac,
          },
        })}
        onConfirm={() => {}}
        onCancel={() => {}}
      />,
    );

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    expect(screen.getByTestId('plan-diff-almanac')).toBeTruthy();
    expect(screen.getByTestId('almanac-card')).toBeTruthy();
    expect(screen.getByText('2026年12月20日')).toBeTruthy();
    expect(screen.getByText(DISCLAIMER)).toBeTruthy();
    expect(screen.getByTestId('almanac-suitable').textContent).toContain('出行');
    expect(screen.getByTestId('almanac-unsuitable').textContent).toContain('开市');
  });

  it('没有黄历时确认弹窗不渲染空壳（无出发日期 / 计算失败降级）', async () => {
    render(
      <PlanDiff
        open
        result={result({
          confirmation: {
            planId: 'plan-1',
            summary: '将新增 2 个景点',
            riskLevel: 'LOW',
            almanac: null,
          },
        })}
        onConfirm={() => {}}
        onCancel={() => {}}
      />,
    );

    await waitFor(() => expect(screen.getByTestId('plan-diff-dialog')).toBeTruthy());
    expect(screen.queryByTestId('plan-diff-almanac')).toBeNull();
    expect(screen.queryByTestId('almanac-card')).toBeNull();
  });
});

describe('行程确认与失效', () => {
  it('区分保留与修改，并显示精确到分的前后预算和差额', () => {
    render(
      <PlanDiff
        open
        result={result({
          diff: {
            retainedItems: [{ id: 10, title: '已入住的酒店', status: 'COMPLETED', dayIndex: 1 }],
            changes: [
              {
                type: 'MODIFY',
                itemId: 11,
                title: '午餐',
                dayIndex: 2,
                startTime: '2026-12-27T12:00:00',
              },
            ],
            budgetBefore: 1900,
            budgetAfter: 1680.01,
          },
        })}
        onConfirm={() => {}}
        onCancel={() => {}}
      />,
    );
    const retained = within(screen.getByRole('region', { name: '保留安排' }));
    const adjusted = within(screen.getByRole('region', { name: '本次调整' }));
    expect(retained.getByText('已入住的酒店')).toBeTruthy();
    expect(retained.getByText('已完成')).toBeTruthy();
    expect(adjusted.queryByText('已入住的酒店')).toBeNull();
    expect(adjusted.getByText('修改')).toBeTruthy();
    expect(adjusted.getByText('第 2 天 · 12:00')).toBeTruthy();
    expect(screen.getByText('¥1,900.00')).toBeTruthy();
    expect(screen.getByText('¥1,680.01')).toBeTruthy();
    expect(screen.getByText('减少 ¥219.99')).toBeTruthy();
  });

  it('有待核实费用时单列已知小计，不把未知金额显示成零差额', () => {
    render(
      <PlanDiff
        open
        result={result({
          budget: { total: 0, pendingCosts: ['往返大交通', '入场券价格'] },
          diff: { changes: [], budgetBefore: 0, budgetAfter: 0 },
        })}
        onConfirm={() => {}}
        onCancel={() => {}}
      />,
    );
    expect(screen.getByText('已知小计')).toBeTruthy();
    expect(screen.getByText(/往返大交通、入场券价格/)).toBeTruthy();
    expect(screen.queryByText('费用不变')).toBeNull();
  });

  it('保留零费用语义，缺失金额时提示未提供', () => {
    render(
      <PlanDiff
        open
        result={result({ diff: { changes: [], budgetBefore: null, budgetAfter: 0 } })}
        onConfirm={() => {}}
        onCancel={() => {}}
      />,
    );
    expect(screen.getByText('未提供')).toBeTruthy();
    expect(screen.getByText('¥0.00')).toBeTruthy();
    expect(screen.queryByText('费用不变')).toBeNull();
  });

  it('失效后移除提交按钮，只响应用户点击重新生成', () => {
    const onRegenerate = vi.fn();
    const onConfirm = vi.fn();
    render(
      <PlanDiff
        open
        result={result({ failureCode: 'PLAN_INVALIDATED', message: '行程已变化，请重新生成。' })}
        onConfirm={onConfirm}
        onCancel={() => {}}
        onRegenerate={onRegenerate}
      />,
    );
    expect(screen.getByText('方案已失效')).toBeTruthy();
    expect(screen.queryByTestId('plan-diff-confirm')).toBeNull();
    expect(onRegenerate).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: '重新生成方案' }));
    expect(onRegenerate).toHaveBeenCalledTimes(1);
    expect(onConfirm).not.toHaveBeenCalled();
  });
});
