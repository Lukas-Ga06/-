import {
  effectiveCompanion,
  submissionIssue,
  guideTextIssue,
  cleanNotes,
  planningInterests,
} from './planningInput';
import type { GuidePreview, GuideSource } from '../../api/travelGuides';
import { decisionSummary } from './guideReview';
import { spanDays } from './parsePrompt';

export type PlanMode = 'guides' | 'scratch';
export type CompanionType = 'alone' | 'partner' | 'friends' | 'parents' | 'kids' | 'other';
export type Pace = 'relaxed' | 'balanced' | 'packed';

export interface GuideInput {
  kind?: GuideSource['kind'];
  postId?: string;
  publishedOn?: string;
  nature?: GuideSource['nature'];
  place?: GuideSource['place'];
  terms?: GuideSource['terms'];
  platform?: GuideSource['platform'];
  url?: string;
  name?: string;
  amount?: number;
  unit?: GuideSource['unit'];
  /** 标题或来源（选填），如「小红书｜伦敦五日景点攻略」 */
  title: string;
  content: string;
}

export interface PlanFormState {
  mode: PlanMode;
  destination: string;
  /** 出发地（可选），留空时不查询跨城交通 */
  origin: string;
  /** 出行时间两种形态：直接给天数，或给具体日期范围 */
  days: number | null;
  startDate: string | null;
  endDate: string | null;
  companion: CompanionType;
  adults: number;
  kids: number;
  budgetEnabled: boolean;
  budget: number | null;
  pace: Pace;
  interests: string[];
  notes: string;
  /** 攻略整合模式专用 */
  guides: GuideInput[];
  privateGuides?: boolean;
  guidePreview?: GuidePreview;
  guideBusy?: boolean;
  selectedGuideIds?: string[];
  focus: string[];
  /** 哪些内容不能被修改（已购门票、必须去的景点等） */
  locked: string;
  rooms: number | null;
  meals: Record<'breakfast' | 'lunch' | 'dinner', number | null>;
  includeIntercity: boolean | null;
  appointments: { title: string; day: number; start: string; end: string }[];
  accepted?: Record<string, string>;
}

export const COMPANION_LABEL: Record<CompanionType, string> = {
  alone: '独自出行',
  partner: '和伴侣出行',
  friends: '和朋友出行',
  parents: '带父母出行',
  kids: '带儿童出行',
  other: '其他组合',
};

export const PACE_LABEL: Record<Pace, string> = {
  relaxed: '轻松悠闲（行程留白更多）',
  balanced: '张弛有度（重点体验与休息兼顾）',
  packed: '尽量多玩（接受更高行程密度）',
};

export const INTEREST_OPTIONS = [
  '经典地标',
  '历史文化',
  '当地美食',
  '自然风景',
  '拍照打卡',
  '购物',
  '亲子体验',
  '小众街区',
] as const;

export const FOCUS_OPTIONS = [
  '减少跨区移动',
  '减少步行',
  '降低行程密度',
  '控制预算',
  '筛选美食',
  '适合父母或儿童',
  '调整景点顺序',
  '保留景点，只优化路线',
] as const;

export { GUIDE_MAX_CHARS, GUIDES_MAX_TOTAL } from './planningInput';

export function emptyPlanForm(): PlanFormState {
  return {
    mode: 'guides',
    destination: '',
    origin: '',
    days: null,
    startDate: null,
    endDate: null,
    companion: 'alone',
    adults: 1,
    kids: 0,
    budgetEnabled: false,
    budget: null,
    pace: 'balanced',
    interests: [],
    notes: '',
    guides: [{ title: '', content: '' }],
    focus: [],
    locked: '',
    rooms: null,
    meals: { breakfast: null, lunch: null, dinner: null },
    includeIntercity: null,
    appointments: [],
  };
}

export function guidesTotalChars(guides: GuideInput[]): number {
  return guides.reduce((sum, g) => sum + g.content.length, 0);
}

export function isFormSubmittable(form: PlanFormState): boolean {
  return !submissionIssue(form);
}

function timeText(form: PlanFormState): string {
  if (form.startDate && form.endDate) {
    const days = spanDays(form.startDate, form.endDate);
    return `${form.startDate} 至 ${form.endDate}${days ? `，共 ${days} 天` : ''}`;
  }
  if (form.days && form.days > 0) {
    return `计划玩 ${form.days} 天`;
  }
  return '';
}

function describeTime(form: PlanFormState): string {
  return timeText(form) || '时间待定';
}

function budgetText(form: PlanFormState): string {
  return form.budgetEnabled && form.budget != null && form.budget > 0 ? `¥${form.budget}` : '灵活';
}

function describeCompanions(form: PlanFormState): string {
  const base = COMPANION_LABEL[effectiveCompanion(form)];
  return `${base}（成人 ${form.adults || 1}，儿童 ${form.kids || 0}）`;
}

/** 结构化需求摘要的一行；value 为空串表示还没填写 */
export interface RequirementRow {
  key: string;
  label: string;
  value: string;
  /** 步骤 1 的必填项：缺失时摘要要显式标红，而不是和可选字段一样显示「未填写」 */
  required: boolean;
}

/**
 * 第 3 步确认页与桌面右侧「需求摘要」共用同一份数据，
 * 保证用户在两处看到的字段口径完全一致（避免一边有预算一边没预算）。
 */
export function describeRequirementRows(form: PlanFormState): RequirementRow[] {
  const usableGuides = form.guides.filter((g) => g.content.trim() && !guideTextIssue(g.content));
  const rows: RequirementRow[] = [
    { key: 'destination', label: '目的地', value: form.destination.trim(), required: true },
    { key: 'origin', label: '出发地', value: form.origin.trim(), required: false },
    { key: 'time', label: '出行时间', value: timeText(form), required: true },
    { key: 'companions', label: '同行人员', value: describeCompanions(form), required: true },
    { key: 'budget', label: '预算', value: budgetText(form), required: false },
    { key: 'pace', label: '旅行节奏', value: PACE_LABEL[form.pace], required: false },
    {
      key: 'interests',
      label: '想体验',
      value: planningInterests(form).join('、'),
      required: false,
    },
    {
      key: 'mode',
      label: '规划方式',
      value:
        form.mode === 'scratch'
          ? '从零规划'
          : form.privateGuides
            ? form.guidePreview
              ? '已核对私有资料'
              : '私有资料（待核对）'
            : usableGuides.length
              ? `从 ${usableGuides.length} 篇攻略提取兴趣`
              : '参考攻略（待填写）',
      required: false,
    },
    { key: 'locked', label: '不可修改项', value: form.locked.trim(), required: false },
    { key: 'notes', label: '特别要求', value: cleanNotes(form), required: false },
  ];
  if (form.mode === 'guides' && form.focus.length > 0) {
    // 优化目标只对攻略整合生效：插在「规划方式」之后，跟着它一起读；
    // 切到从零规划后不再展示，避免摘要里出现不会提交的字段
    const modeIndex = rows.findIndex((row) => row.key === 'mode');
    rows.splice(modeIndex + 1, 0, {
      key: 'focus',
      label: '重点优化',
      value: form.focus.join('、'),
      required: false,
    });
  }
  if (form.mode === 'guides' && form.privateGuides && form.guidePreview) {
    const selected = form.guidePreview.candidates.filter((c) =>
      form.selectedGuideIds?.includes(c.candidateId),
    );
    rows.push({
      key: 'selection',
      label: '参考候选',
      value: selected.length
        ? selected.map((item) => decisionSummary(item, form.guidePreview)).join('；') +
          '（暂不排程、计价）'
        : '',
      required: true,
    });
  }
  const recorded = [
    form.rooms == null ? '' : form.rooms + ' 间房',
    form.includeIntercity == null ? '' : form.includeIntercity ? '含大交通' : '不含大交通',
    ...(['breakfast', 'lunch', 'dinner'] as const).map((key, i) =>
      form.meals[key] == null ? '' : ['早餐', '午餐', '晚餐'][i] + form.meals[key] + ' 次',
    ),
    ...form.appointments.map((a) => '第 ' + a.day + ' 天 ' + a.start + '–' + a.end + ' ' + a.title),
  ].filter(Boolean);
  if (recorded.length)
    rows.push({
      key: 'recorded',
      label: '仅记录，未参与排程与计价',
      value: recorded.join('、'),
      required: false,
    });
  return rows;
}

/** 聊天记录里展示用的短摘要（攻略正文不进聊天气泡） */
export function compilePlanSummary(form: PlanFormState): string {
  const parts = [form.destination.trim() || '目的地待定'];
  parts.push(describeTime(form));
  parts.push(describeCompanions(form));
  if (form.mode === 'guides' && form.privateGuides) {
    parts.push('已核对 ' + (form.selectedGuideIds?.length ?? 0) + ' 个候选');
  } else if (form.mode === 'guides') {
    const usable = form.guides.filter((g) => g.content.trim() && !guideTextIssue(g.content));
    parts.push(`从 ${usable.length} 篇攻略提取兴趣`);
  }
  return `结构化需求提交：${parts.join(' · ')}`;
}
