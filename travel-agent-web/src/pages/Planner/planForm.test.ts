import { buildPlanningInput } from './planningInput';
import { describe, expect, it } from 'vitest';
import {
  compilePlanSummary,
  describeRequirementRows,
  emptyPlanForm,
  guidesTotalChars,
  isFormSubmittable,
  type PlanFormState,
} from './planForm';

function guidesForm(overrides: Partial<PlanFormState> = {}): PlanFormState {
  return {
    ...emptyPlanForm(),
    destination: '东京',
    days: 3,
    guides: [
      { title: '小红书｜东京五日', content: '第一天浅草寺，第二天涩谷。' },
      { title: '', content: '筑地市场吃海鲜。' },
    ],
    focus: ['减少步行', '筛选美食'],
    locked: '第三天下午已购买teamLab门票，请勿移动。',
    ...overrides,
  };
}

describe('planForm 编译器', () => {
  it('攻略只提供兴趣标签和字数，标题及正文不进入请求', () => {
    const input = buildPlanningInput(guidesForm({ origin: '上海' }));
    expect(input).toMatchObject({
      origin: '上海',
      destination: '东京',
      days: 3,
      focus: ['减少步行', '筛选美食'],
      locked: '第三天下午已购买teamLab门票，请勿移动。',
    });
    expect(input.guideLengths).toHaveLength(2);
    expect(JSON.stringify(input)).not.toMatch(/小红书|筑地市场/);
  });
  it('从零规划不会携带已隐藏的资料和停用预算', () => {
    const input = buildPlanningInput(
      guidesForm({ mode: 'scratch', budget: 3000, budgetEnabled: false }),
    );
    expect(input.focus).toEqual([]);
    expect(input.guideLengths).toEqual([]);
    expect(input.budgetCny).toBeUndefined();
  });
  it('不允许日期范围和天数矛盾', () => {
    expect(isFormSubmittable(guidesForm({ startDate: '2027-11-01', endDate: '2027-11-05' }))).toBe(
      false,
    );
  });

  it('isFormSubmittable：缺目的地/时间/攻略正文都不可提交', () => {
    expect(isFormSubmittable(guidesForm())).toBe(true);
    expect(isFormSubmittable(guidesForm({ destination: ' ' }))).toBe(false);
    expect(isFormSubmittable(guidesForm({ days: null }))).toBe(false);
    expect(isFormSubmittable(guidesForm({ guides: [{ title: '', content: '   ' }] }))).toBe(false);
    expect(isFormSubmittable(guidesForm({ mode: 'scratch', guides: [] }))).toBe(true);
  });

  it('guidesTotalChars 统计全部正文长度', () => {
    expect(
      guidesTotalChars([
        { title: '', content: '12345' },
        { title: 'x', content: '1234' },
      ]),
    ).toBe(9);
  });

  it('compilePlanSummary 不包含攻略正文', () => {
    const summary = compilePlanSummary(guidesForm());
    expect(summary).toContain('东京');
    expect(summary).toContain('计划玩 3 天');
    expect(summary).toContain('从 2 篇攻略提取兴趣');
    expect(summary).not.toContain('浅草寺');
  });
});

describe('describeRequirementRows（第 3 步确认页 / 右侧摘要共用）', () => {
  it('攻略模式：带上攻略篇数、重点优化与不可修改项', () => {
    const rows = describeRequirementRows(guidesForm());
    const valueOf = (key: string) => rows.find((row) => row.key === key)?.value;

    expect(valueOf('destination')).toBe('东京');
    expect(valueOf('time')).toBe('计划玩 3 天');
    expect(valueOf('companions')).toContain('成人 1');
    expect(valueOf('budget')).toBe('灵活');
    expect(valueOf('pace')).toContain('张弛有度');
    expect(valueOf('mode')).toBe('从 2 篇攻略提取兴趣');
    expect(valueOf('focus')).toBe('减少步行、筛选美食');
    expect(valueOf('locked')).toContain('teamLab');
    // 重点优化排在规划方式之后，读起来是「怎么规划 → 优化什么」
    expect(rows.findIndex((row) => row.key === 'focus')).toBe(
      rows.findIndex((row) => row.key === 'mode') + 1,
    );
  });

  it('尚未添加攻略时提示待填写，摘要不声称已提取兴趣', () => {
    expect(describeRequirementRows(emptyPlanForm()).find((row) => row.key === 'mode')?.value).toBe(
      '参考攻略（待填写）',
    );
  });

  it('从零规划：不展示只对攻略整合生效的「重点优化」', () => {
    const rows = describeRequirementRows(guidesForm({ mode: 'scratch' }));
    expect(rows.some((row) => row.key === 'focus')).toBe(false);
    expect(rows.find((row) => row.key === 'mode')?.value).toBe('从零规划');
  });

  it('必填项未填时 value 为空串并标记 required，供摘要标红', () => {
    const rows = describeRequirementRows({ ...emptyPlanForm(), days: null });
    const destination = rows.find((row) => row.key === 'destination');
    const time = rows.find((row) => row.key === 'time');
    expect(destination).toMatchObject({ value: '', required: true });
    expect(time).toMatchObject({ value: '', required: true });
  });

  it('出发地是可选行：填了显示值，没填显示空值且不标 required', () => {
    const rows = describeRequirementRows(guidesForm({ origin: '上海' }));
    const origin = rows.find((row) => row.key === 'origin');
    expect(origin).toMatchObject({ value: '上海', required: false });
    // 出发地紧跟目的地
    expect(rows.findIndex((row) => row.key === 'origin')).toBe(
      rows.findIndex((row) => row.key === 'destination') + 1,
    );
    expect(describeRequirementRows(guidesForm()).find((row) => row.key === 'origin')?.value).toBe(
      '',
    );
  });
});
