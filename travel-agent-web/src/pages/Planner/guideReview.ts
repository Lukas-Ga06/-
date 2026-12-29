import type { GuideCandidate, GuideSource } from '../../api/travelGuides';
import type { PlanFormState } from './planForm';

export const units = { PERSON: '每人', ROOM_NIGHT: '每间每晚', TOTAL: '整单' } as const;
export const natureLabels = {
  EXPERIENCE: '游记体验',
  PROMOTION: '推广信息',
  OFFER: '商家报价',
  PREFERENCE: '个人偏好',
  SEARCH: '搜索线索',
  OFFICIAL: '自述官方来源，未核实',
} satisfies Record<NonNullable<GuideSource['nature']>, string>;

export function candidateLabel(item: GuideCandidate) {
  const branch = item.evidence?.find((e) => e.place?.branch)?.place.branch;
  const address = item.evidence?.find((e) => e.place?.address)?.place.address;
  return [item.name, branch && !item.name.includes(branch) && branch, address]
    .filter(Boolean)
    .join(' · ');
}

export function adoptedQuote(item: GuideCandidate) {
  if (item.manualPrice || item.amount == null) return undefined;
  return item.evidence?.find(
    (e) =>
      !e.searchHint &&
      (item.quoteId
        ? item.quoteId === e.id
        : e.amount === item.amount && e.unit === item.unit && !referenceOnly(e.terms)),
  );
}

export function referenceOnly(terms: GuideSource['terms']) {
  const today = new Date(Date.now() + 8 * 3600000).toISOString().slice(0, 10);
  return !!(
    (terms?.currency && terms.currency !== 'CNY') ||
    (terms?.validUntil && terms.validUntil < today) ||
    (terms?.date && terms.date < today)
  );
}

export function candidateIssue(item: GuideCandidate, form: PlanFormState, days: number) {
  if (!item.included) return null;
  if (item.conflicts?.length) return item.conflicts[0];
  const slot = item.slot;
  if (slot && slot.day > days) return '固定时段超出行程天数';
  if (
    slot &&
    form.appointments.some((a) => a.day === slot.day && a.start < slot.end && slot.start < a.end)
  )
    return '固定时段和表单预约重叠';
  const quote = adoptedQuote(item);
  const terms = quote?.terms;
  if (
    !item.manualPrice &&
    item.amount != null &&
    item.evidence?.length &&
    (!quote || referenceOnly(terms))
  )
    return '报价已失效，请重新核对';
  if (
    terms?.date &&
    (!form.startDate ||
      !form.endDate ||
      terms.date < form.startDate ||
      terms.date > form.endDate ||
      (slot && Date.parse(terms.date) !== Date.parse(form.startDate) + (slot.day - 1) * 86400000))
  ) {
    return '报价日期与行程不符，请选其他报价或标记待核实';
  }
  return null;
}

export function decisionSummary(item: GuideCandidate, sources?: PlanFormState['guidePreview']) {
  const slot = item.slot;
  const chosen = adoptedQuote(item);
  const terms = chosen?.terms;
  const source = chosen && sources?.sources.findIndex((s) => s.sourceId === chosen.sourceId);
  const price =
    item.amount != null && item.unit ? '¥' + item.amount + ' / ' + units[item.unit] : '价格待核实';
  return [
    candidateLabel(item),
    item.category && { ATTRACTION: '景点', RESTAURANT: '餐饮', HOTEL: '住宿' }[item.category],
    !slot && item.durationMinutes && item.durationMinutes + ' 分钟',
    item.required && '必去',
    slot && '第 ' + slot.day + ' 天 ' + slot.start + '–' + slot.end,
    item.manualPrice ? '手填估价 ' + price : price,
    source != null && source >= 0 && '报价来自资料 ' + (source + 1),
    terms?.date,
    terms?.validUntil && '有效至 ' + terms.validUntil,
    terms?.taxIncluded != null && (terms.taxIncluded ? '含税' : '未税'),
    terms?.roomType,
    terms?.audience,
    terms?.quantity && '数量 ' + terms.quantity,
    terms?.scope,
    item.independentSources && item.independentSources + ' 个独立来源',
  ]
    .filter(Boolean)
    .join(' · ');
}
