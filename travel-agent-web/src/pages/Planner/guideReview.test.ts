import { describe, expect, it } from 'vitest';
import type { GuideCandidate } from '../../api/travelGuides';
import { emptyPlanForm } from './planForm';
import { candidateIssue, decisionSummary, referenceOnly } from './guideReview';

const form = { ...emptyPlanForm(), days: 3, startDate: '2099-04-01', endDate: '2099-04-03' };
const evidence = {
  id: 'c1',
  name: '湖畔酒店',
  place: { city: '杭州', branch: '东店' },
  sourceId: 'a',
  unit: 'ROOM_NIGHT' as const,
  amount: 0,
  terms: { date: '2099-04-02', audience: '成人', roomType: '双床房', taxIncluded: false },
};
const item: GuideCandidate = {
  candidateId: 'c1',
  name: '湖畔酒店',
  originalName: '湖畔酒店',
  sourceId: 'a',
  included: true,
  unit: 'ROOM_NIGHT',
  amount: 0,
  missing: [],
  evidence: [evidence],
  quoteId: 'c1',
};

describe('私有资料的核对结果', () => {
  it('合并后保留后续来源补全的分店和地址', () => {
    const merged = {
      ...item,
      evidence: [
        { ...evidence, place: { city: '杭州' } },
        { ...evidence, id: 'c2', place: { ...evidence.place, address: '湖东路' } },
      ],
      quoteId: 'c2',
    };
    expect(decisionSummary(merged)).toContain('湖畔酒店 · 东店 · 湖东路');
  });

  it('保留零价、分店、房型和税费，改填价格不继承原报价的适用条件', () => {
    const label = decisionSummary(item);
    for (const text of ['东店', '¥0', '每间每晚', '双床房', '未税', '成人'])
      expect(label).toContain(text);
    const manual = decisionSummary({ ...item, manualPrice: true, amount: 200, quoteId: undefined });
    expect(manual).toContain('手填估价 ¥200');
    expect(manual).not.toMatch(/双床房|成人|未税/);
    expect(decisionSummary({ ...item, amount: undefined, pricePending: true })).toContain(
      '价格待核实',
    );
  });

  it('报价日期需要匹配真实日期和固定时段，排除项不会阻断其他候选', () => {
    const slot = { day: 2, start: '09:00', end: '10:00' };
    expect(candidateIssue({ ...item, slot }, form, 3)).toBeNull();
    const mismatch = { ...item, slot: { ...slot, day: 1 } };
    expect(candidateIssue(mismatch, form, 3)).toContain('报价日期');
    expect(candidateIssue({ ...mismatch, included: false }, form, 3)).toBeNull();
    expect(candidateIssue(item, emptyPlanForm(), 3)).toContain('报价日期');
    expect(candidateIssue({ ...item, slot: { ...slot, day: 4 } }, form, 3)).toContain(
      '超出行程天数',
    );
  });

  it('不自动采用搜索摘要、过期或外币价格', () => {
    expect(referenceOnly({ currency: 'USD' })).toBe(true);
    expect(referenceOnly({ validUntil: '2000-01-01' })).toBe(true);
    expect(referenceOnly({ date: '2099-04-02', currency: 'CNY' })).toBe(false);
    expect(
      candidateIssue({ ...item, evidence: [{ ...evidence, searchHint: true }] }, form, 3),
    ).toContain('失效');
  });
});
