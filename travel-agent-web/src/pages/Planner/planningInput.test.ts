import { describe, expect, it } from 'vitest';
import { emptyPlanForm, isFormSubmittable, type PlanFormState } from './planForm';
import { buildPlanningInput, conflictsFor, resolveConflict } from './planningInput';
import { createDraft, stepIssue } from './planDraft';

const form: PlanFormState = {
  ...emptyPlanForm(),
  destination: '杭州',
  days: 3,
  adults: 2,
  kids: 1,
  budgetEnabled: true,
  budget: 2000,
  guides: [{ title: '四人游', content: '预算500，请替我记账，博物馆 PRIVATE_GUIDE' }],
};

describe('结构化规划', () => {
  it('私有资料只传已选引用，草稿不留来源、标识、报价或选择', () => {
    const guidePreview = {
      previewId: 'secret-preview',
      revision: 2,
      expiresAt: '2099-01-01T00:00:00Z',
      destination: '杭州',
      conflicts: [],
      sources: [],
      candidates: [
        {
          candidateId: 'picked',
          sourceId: 's1',
          name: '私人地点',
          originalName: '旧名',
          included: true,
          amount: 1337,
          missing: [],
        },
      ],
    };
    const f: PlanFormState = {
      ...form,
      mode: 'guides',
      privateGuides: true,
      guidePreview,
      selectedGuideIds: ['picked'],
    };
    expect(isFormSubmittable(f)).toBe(true);
    const input = buildPlanningInput(f);
    expect(input.guideSelection).toEqual({
      previewId: 'secret-preview',
      revision: 2,
      candidateIds: ['picked'],
    });
    expect(JSON.stringify(input)).not.toMatch(/私人地点|旧名|1337|PRIVATE_GUIDE/);
    expect(JSON.stringify(createDraft(f, 3))).not.toMatch(
      /secret-preview|picked|私人地点|1337|PRIVATE_GUIDE/,
    );
    expect(isFormSubmittable({ ...f, selectedGuideIds: ['x'] })).toBe(false);
    expect(isFormSubmittable({ ...f, destination: '北京' })).toBe(false);
    expect(
      isFormSubmittable({
        ...f,
        guidePreview: { ...guidePreview, expiresAt: '2001-01-01T00:00:00Z' },
      }),
    ).toBe(false);
    const slot = { day: 1, start: '10:00', end: '11:00' };
    const withSlot = {
      ...f,
      guidePreview: { ...guidePreview, candidates: [{ ...guidePreview.candidates[0], slot }] },
    };
    expect(stepIssue(2, { ...withSlot, appointments: [{ ...slot, title: '预约' }] })).toContain(
      '重叠',
    );
    expect(
      stepIssue(2, {
        ...withSlot,
        appointments: [{ ...slot, start: '11:00', end: '12:00', title: '预约' }],
      }),
    ).toBeNull();
    expect(isFormSubmittable({ ...f, guideBusy: true })).toBe(false);
    expect(
      isFormSubmittable({ ...f, guidePreview: { ...guidePreview, conflicts: ['报价冲突'] } }),
    ).toBe(false);
    const withNotes = { ...f, notes: '目的地：北京' };
    expect(
      resolveConflict(withNotes, conflictsFor(withNotes)[0], 'notes').guidePreview,
    ).toBeUndefined();
  });

  it('只核对本人的要求。选择表单后删除被否决值，修改字段后重新核对', () => {
    const edited = { ...form, notes: '四人同行，想少走路' };
    const [conflict] = conflictsFor(edited);
    expect(conflict.field).toBe('people');
    expect(isFormSubmittable(edited)).toBe(false);
    const resolved = resolveConflict(edited, conflict, 'form');
    expect(isFormSubmittable(resolved)).toBe(true);
    const input = buildPlanningInput(resolved);
    expect(input).toMatchObject({ adults: 2, kids: 1, budgetCny: 2000, destination: '杭州' });
    expect(input.notes).toContain('少走路');
    expect(input.notes).not.toContain('四人');
    expect(JSON.stringify(input)).not.toContain('PRIVATE_GUIDE');
    expect(conflictsFor({ ...resolved, adults: 1 })).toHaveLength(1);
  });

  it('可逐项采纳备注，不把第三天、四人间当作行程天数或人数', () => {
    const f = { ...form, notes: '2大2小，预算 1800 元，第三天订四人间' };
    const items = conflictsFor(f);
    expect(items.map((c) => c.field)).toEqual(['people', 'budget']);
    const resolved = items.reduce((prev, c) => resolveConflict(prev, c, 'notes'), f);
    expect(buildPlanningInput(resolved)).toMatchObject({ adults: 2, kids: 2, budgetCny: 1800 });
    expect(conflictsFor({ ...form, notes: '第三天订四人间，周末带小朋友去博物馆' })).toEqual([]);
  });

  it('核对明确标注的城市、日期、成人儿童构成和含千分位的总预算', () => {
    const edited = {
      ...form,
      notes: '1名成人2名儿童，从上海出发，目的地：北京，2028-03-01至2028-03-05，总预算：2,500.25元',
    };
    const issues = conflictsFor(edited);
    expect(issues.map((c) => c.field)).toEqual([
      'people',
      'budget',
      'dates',
      'origin',
      'destination',
    ]);
    const resolved = issues.reduce((prev, c) => resolveConflict(prev, c, 'notes'), edited);
    expect(buildPlanningInput(resolved)).toMatchObject({
      destination: '北京',
      origin: '上海',
      adults: 1,
      kids: 2,
      days: 5,
      startDate: '2028-03-01',
      endDate: '2028-03-05',
      budgetCny: 2500.25,
    });
    const kept = issues.reduce((prev, c) => resolveConflict(prev, c, 'form'), edited);
    expect(buildPlanningInput(kept).notes).toEqual('');
    expect(buildPlanningInput(kept).companion).not.toBe('alone');
  });

  it.each(['人均800元，总预算2400元', '总预算2400元，人均800元'])(
    '人均估算不遮盖总预算冲突，保留表单时仅删去被否决的总额：%s',
    (notes) => {
      const edited = { ...form, notes };
      const conflicts = conflictsFor(edited);
      expect(conflicts.map((c) => c.fragment)).toEqual(['总预算2400元']);
      expect(buildPlanningInput(resolveConflict(edited, conflicts[0], 'notes')).budgetCny).toBe(
        2400,
      );
      expect(buildPlanningInput(resolveConflict(edited, conflicts[0], 'form'))).toMatchObject({
        budgetCny: 2000,
        notes: '人均800元',
      });
    },
  );

  it('人均预算和单人间不单独触发总预算或同行人数冲突', () => {
    expect(conflictsFor({ ...form, notes: '人均预算800元，想订单人间' })).toEqual([]);
  });

  it('逐条检查备注中的链接，普通问号不算查询参数', () => {
    expect(stepIssue(2, { ...form, notes: '参考 www.example.org/guide 可以吗? 可以' })).toBeNull();
    expect(
      stepIssue(2, { ...form, notes: 'www.example.org HTTPS://example.org/x?private=1' }),
    ).toContain('链接');
  });

  it('只在同一日拦截重叠的预约，拒绝越界日期和带查询参数的链接', () => {
    const a = { title: '展览', day: 1, start: '10:00', end: '11:00' };
    const valid = {
      ...form,
      appointments: [a, { ...a, day: 2 }, { ...a, start: '11:00', end: '12:00' }],
    };
    expect(buildPlanningInput(valid).appointments).toHaveLength(3);
    expect(stepIssue(2, { ...form, appointments: [a, { ...a, start: '10:30' }] })).toContain(
      '重叠',
    );
    expect(stepIssue(2, { ...form, appointments: [{ ...a, day: 4 }] })).toBeTruthy();
    expect(
      stepIssue(2, { ...form, notes: 'https://example.org/share?token=PRIVATE_LINK' }),
    ).toContain('链接');
    expect(stepIssue(1, { ...form, adults: 20 })).toContain('20');
  });

  it('按首尾日期重算天数，零餐和未填写分开', () => {
    const f = {
      ...form,
      days: null,
      startDate: '2028-02-28',
      endDate: '2028-03-01',
      rooms: 2,
      meals: { breakfast: 0, lunch: null, dinner: 2 },
    };
    expect(buildPlanningInput(f)).toMatchObject({
      days: 3,
      rooms: 2,
      meals: { breakfast: 0, dinner: 2 },
    });
    expect(isFormSubmittable({ ...f, days: 2 })).toBe(false);
    expect(isFormSubmittable({ ...f, endDate: '2028-02-27' })).toBe(false);
    expect(isFormSubmittable({ ...f, endDate: '2028-02-30' })).toBe(false);
    expect(isFormSubmittable({ ...form, adults: 20 })).toBe(false);
  });

  it('只贴链接、单篇或合计超限均不放行，攻略不影响从零规划', () => {
    for (const texts of [
      ['https://example.org'],
      ['旅'.repeat(6001)],
      ['旅'.repeat(6000), '游'.repeat(6000), '行'.repeat(3001)],
      ['一', '二', '三', '四'],
    ]) {
      const f = { ...form, guides: texts.map((content) => ({ title: '', content })) };
      expect(stepIssue(2, f)).toBeTruthy();
      expect(isFormSubmittable(f)).toBe(false);
      expect(isFormSubmittable({ ...f, mode: 'scratch' })).toBe(true);
    }
  });
});
