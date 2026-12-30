import type { ApiSchema } from '../../types/api-contract';
import type { PlanFormState } from './planForm';
import { candidateIssue } from './guideReview';
import { guideInterests, KNOWN_CITIES, parsePlanPrompt, spanDays } from './parsePrompt';

export const GUIDE_MAX_CHARS = 6000;
export const GUIDES_MAX_TOTAL = 15000;
const within = (n: number, min: number, max: number) => Number.isInteger(n) && n >= min && n <= max;

export function hasQueryLink(text: string) {
  return text.match(/(?:https?:\/\/|www\.)\S*/gi)?.some((link) => link.includes('?')) ?? false;
}

export function effectiveCompanion(form: PlanFormState) {
  return form.companion === 'alone' && form.adults + form.kids > 1 ? 'other' : form.companion;
}

export function duration(form: PlanFormState) {
  return form.startDate && form.endDate ? spanDays(form.startDate, form.endDate) : (form.days ?? 0);
}

export function basicIssue(form: PlanFormState) {
  if (!form.destination.trim()) return '先填写目的地';
  if ([form.destination, form.origin].some(hasQueryLink)) return '请移除城市名称中含查询参数的链接';
  if (form.destination.length > 60 || form.origin.length > 60) return '目的地和出发地各限 60 字';
  if (Boolean(form.startDate) !== Boolean(form.endDate)) return '请填写完整起止日期';
  if (!form.startDate && form.days == null) return '请填写出行时间';
  const days = duration(form);
  if (!within(days, 1, 30)) return '请核对起止日期，旅行天数应为 1～30 天';
  if (form.days != null && days !== form.days) return '旅行天数和所选日期对不上，请选择保留哪一项';
  if (form.adults + form.kids > 20) return '成人和儿童合计不能超过 20 人';
  if (!within(form.adults, 1, 20) || !within(form.kids, 0, 19)) return '请填写同行人数';
  return null;
}

export function guideTextIssue(text: string) {
  if (!text.trim()) return null;
  if (text.length > GUIDE_MAX_CHARS) return '正文超出 ' + (text.length - GUIDE_MAX_CHARS) + ' 字';
  if (!text.replace(/(?:https?:\/\/|www\.)\S+/gi, '').trim())
    return '只有链接，请补充攻略正文或移除链接';
  return null;
}

export function preferenceIssue(form: PlanFormState) {
  if (form.mode === 'guides' && form.privateGuides) {
    if (form.guideBusy) return '正在保存核对结果';
    const preview = form.guidePreview;
    if (!preview || !preview.revision || preview.destination !== form.destination.trim())
      return '请先生成私有预览并核对资料';
    if (Date.parse(preview.expiresAt) <= Date.now()) return '资料预览已过期，请重新生成预览';
    for (const item of preview.candidates) {
      const issue = candidateIssue(item, form, duration(form));
      if (issue) return item.name + ' · ' + issue;
    }
    if (preview.conflicts.length) return '请先处理资料冲突';
    if (
      !form.selectedGuideIds?.length ||
      !form.selectedGuideIds.every((id) =>
        preview.candidates.some((c) => c.candidateId === id && c.included),
      )
    )
      return '请至少纳入一个有效候选，或改为从零规划';
  } else if (form.mode === 'guides') {
    if (form.guides.length > 3)
      return '最多添加 3 篇攻略，已超出 ' + (form.guides.length - 3) + ' 篇';
    if (!form.guides.some((g) => g.content.trim()))
      return '攻略模式至少需要一篇攻略正文，或切换为「我还没有攻略」';
    let total = 0;
    for (const [i, g] of form.guides.entries()) {
      const issue = guideTextIssue(g.content);
      if (issue) return '第 ' + (i + 1) + ' 篇' + issue;
      total += g.content.length;
    }
    if (total > GUIDES_MAX_TOTAL)
      return '攻略合计超出 ' + (total - GUIDES_MAX_TOTAL) + ' 字，请删减后继续';
  }
  const b = form.budget;
  if (
    form.budgetEnabled &&
    (b == null || !Number.isFinite(b) || b <= 0 || b > 1000000 || Number(b.toFixed(2)) !== b)
  )
    return '总预算应在 0.01～1,000,000 元之间，最多两位小数';
  if ([form.notes, form.locked, ...form.appointments.map((a) => a.title)].some(hasQueryLink))
    return '请移除需求中含查询参数的链接';
  if (form.notes.length > 500 || form.locked.length > 300)
    return '特别要求限 500 字，不可修改项限 300 字';
  const days = duration(form);
  if (form.rooms != null && !within(form.rooms, 1, 20)) return '房间数应为 1～20 间';
  if (Object.values(form.meals).some((v) => v != null && !within(v, 0, days)))
    return '每种餐次不能超过行程天数';
  if (form.appointments.length > 30) return '最多记录 30 个预约';
  const time = /^([01]\d|2[0-3]):[0-5]\d$/;
  for (const [i, a] of form.appointments.entries()) {
    if (
      !a.title.trim() ||
      a.title.length > 100 ||
      !within(a.day, 1, days) ||
      !time.test(a.start) ||
      !time.test(a.end) ||
      a.start >= a.end
    )
      return '请核对第 ' + (i + 1) + ' 个预约的名称、日期和起止时间';
    if (
      form.appointments
        .slice(0, i)
        .some((other) => a.day === other.day && a.start < other.end && other.start < a.end)
    )
      return '第 ' + a.day + ' 天的预约时间重叠，请调整';
  }
  return null;
}

export interface RequirementConflict {
  field: 'people' | 'budget' | 'days' | 'dates' | 'destination' | 'origin';
  label: string;
  current: string;
  fragment: string;
  patch: Partial<PlanFormState>;
}

function comparisons(form: PlanFormState) {
  const note = parsePlanPrompt(form.notes);
  const matches: RequirementConflict[] = [];
  function compare(
    field: RequirementConflict['field'],
    label: string,
    current: string,
    patch: Partial<PlanFormState>,
  ) {
    const fragment = note.fragments[field];
    if (fragment && note.confidence[field] === 'high')
      matches.push({ field, label, current, fragment, patch });
  }
  const specifiedKids = /小|儿童|孩子/.test(note.fragments.people ?? '');
  if (
    form.adults + form.kids !== note.adults + note.kids ||
    (specifiedKids && form.kids !== note.kids)
  ) {
    compare('people', '同行人数', form.adults + ' 成人、' + form.kids + ' 儿童', {
      adults: note.adults,
      kids: note.kids,
    });
  }
  if (
    note.budget !== null &&
    note.budget !== (form.budgetEnabled ? form.budget : null) &&
    /^总?预算/.test(note.fragments.budget ?? '')
  ) {
    compare('budget', '总预算', form.budgetEnabled ? '¥' + form.budget : '灵活', {
      budgetEnabled: true,
      budget: note.budget,
    });
  }
  if (note.days && note.days !== duration(form)) {
    compare('days', '旅行天数', duration(form) + ' 天', {
      days: note.days,
      startDate: null,
      endDate: null,
    });
  }
  if (
    note.startDate &&
    note.endDate &&
    (note.startDate !== form.startDate || note.endDate !== form.endDate)
  ) {
    compare(
      'dates',
      '出行日期',
      form.startDate ? form.startDate + ' 至 ' + form.endDate : duration(form) + ' 天',
      { startDate: note.startDate, endDate: note.endDate, days: null },
    );
  }
  if (note.origin && note.origin !== form.origin.trim())
    compare('origin', '出发地', form.origin || '未指定', { origin: note.origin });
  if (
    note.destination &&
    (KNOWN_CITIES.includes(note.destination) || note.fragments.destination?.startsWith('目的地')) &&
    note.destination !== form.destination.trim()
  ) {
    compare('destination', '目的地', form.destination, { destination: note.destination });
  }
  return matches;
}

function signature(c: RequirementConflict) {
  return JSON.stringify([c.current, c.fragment]);
}

export function conflictsFor(form: PlanFormState) {
  return comparisons(form).filter((c) => form.accepted?.[c.field] !== signature(c));
}

export function resolveConflict(
  form: PlanFormState,
  c: RequirementConflict,
  choice: 'form' | 'notes',
): PlanFormState {
  if (choice === 'notes') {
    const next = { ...form, ...c.patch };
    if (next.destination !== form.destination) {
      next.guidePreview = undefined;
      next.selectedGuideIds = undefined;
    }
    return next;
  }
  return { ...form, accepted: { ...form.accepted, [c.field]: signature(c) } };
}

export function cleanNotes(form: PlanFormState) {
  let notes = form.notes;
  for (const c of comparisons(form)) {
    if (form.accepted?.[c.field] === signature(c)) notes = notes.replace(c.fragment, '');
  }
  return notes.replace(/^[\s，,、；;。]+|[\s，,、；;]+$/g, '');
}

export function planningInterests(form: PlanFormState) {
  const hints =
    form.mode === 'guides' && !form.privateGuides
      ? form.guides.flatMap((g) => guideInterests(g.content))
      : [];
  return Array.from(new Set([...form.interests, ...hints]));
}

export function submissionIssue(form: PlanFormState) {
  return (
    basicIssue(form) ??
    preferenceIssue(form) ??
    (conflictsFor(form).length ? '请核对表单和特别要求中的不同信息' : null)
  );
}

export function buildPlanningInput(form: PlanFormState): ApiSchema<'PlanningInput'> {
  const issue = submissionIssue(form);
  if (issue) throw new Error(issue);
  const guides =
    form.mode === 'guides' && !form.privateGuides
      ? form.guides.filter((g) => g.content.trim())
      : [];
  const preview = form.mode === 'guides' && form.privateGuides ? form.guidePreview : undefined;
  return {
    guideSelection:
      preview?.revision && form.selectedGuideIds
        ? {
            previewId: preview.previewId,
            revision: preview.revision,
            candidateIds: form.selectedGuideIds,
          }
        : undefined,
    destination: form.destination.trim(),
    origin: form.origin.trim() || undefined,
    days: duration(form),
    startDate: form.startDate ?? undefined,
    endDate: form.endDate ?? undefined,
    adults: form.adults,
    kids: form.kids,
    companion: effectiveCompanion(form),
    pace: form.pace,
    budgetCny: form.budgetEnabled ? (form.budget ?? undefined) : undefined,
    interests: planningInterests(form),
    focus: preview || guides.length ? form.focus : [],
    notes: cleanNotes(form),
    locked: form.locked.trim(),
    guideLengths: guides.map((g) => g.content.length),
    rooms: form.rooms ?? undefined,
    includeIntercity: form.includeIntercity ?? undefined,
    meals: {
      breakfast: form.meals.breakfast ?? undefined,
      lunch: form.meals.lunch ?? undefined,
      dinner: form.meals.dinner ?? undefined,
    },
    appointments: form.appointments.map(({ day, start, end, title }) => ({
      day,
      start,
      end,
      title: title.trim(),
    })),
  };
}
