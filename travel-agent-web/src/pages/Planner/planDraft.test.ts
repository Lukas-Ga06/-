import { describe, expect, it } from 'vitest';
import { emptyPlanForm, type PlanFormState } from './planForm';
import {
  clearDraft,
  removeLegacyDraft,
  createDraft,
  DRAFT_STORAGE_KEY,
  DRAFT_VERSION,
  hasGuideContent,
  hasPlanTime,
  hasRequirementInput,
  isDraftUsable,
  nextStep,
  PLANNER_STEPS,
  prevStep,
  readDraft,
  saveDraft,
  stepIssue,
  type DraftStorage,
} from './planDraft';

/** 内存存储：草稿逻辑不依赖真实 localStorage，测试也不该共享浏览器状态 */
class MemoryStorage implements DraftStorage {
  private readonly map = new Map<string, string>();

  getItem(key: string): string | null {
    return this.map.has(key) ? this.map.get(key)! : null;
  }

  setItem(key: string, value: string): void {
    this.map.set(key, value);
  }

  removeItem(key: string): void {
    this.map.delete(key);
  }
}

/** 读写都会抛异常的存储：模拟隐私模式/配额已满 */
const brokenStorage: DraftStorage = {
  getItem: () => {
    throw new Error('denied');
  },
  setItem: () => {
    throw new Error('quota');
  },
  removeItem: () => {
    throw new Error('denied');
  },
};

function filledForm(): PlanFormState {
  return {
    ...emptyPlanForm(),
    destination: '上海',
    days: 3,
    notes: '不吃辣',
    interests: ['当地美食'],
    guides: [{ title: '小红书｜上海三日', content: '外滩、豫园、陆家嘴' }],
  };
}

describe('planDraft · 草稿读写', () => {
  it('保存可恢复的表单字段、步骤和时间，排除攻略标题和正文', () => {
    const storage = new MemoryStorage();
    const form = filledForm();
    const draft = createDraft(form, 2, 1_700_000_000_000);

    expect(saveDraft(draft, storage)).toBe(true);

    const restored = readDraft(storage);
    expect(restored).not.toBeNull();
    expect(restored!.form).toEqual({ ...form, guides: [{ title: '', content: '' }] });
    expect(storage.getItem(DRAFT_STORAGE_KEY)).not.toContain('外滩');
    expect(storage.getItem(DRAFT_STORAGE_KEY)).not.toContain('小红书');
    expect(restored!.step).toBe(2);
    expect(restored!.updatedAt).toBe(1_700_000_000_000);
    expect(restored!.version).toBe(DRAFT_VERSION);
  });

  it('不传存储时用默认存储（浏览器里是 localStorage）', () => {
    localStorage.clear();
    expect(saveDraft(createDraft(filledForm(), 3))).toBe(true);
    expect(readDraft()?.form.destination).toBe('上海');

    clearDraft();
    expect(readDraft()).toBeNull();
    localStorage.clear();
  });

  it('仅当前账号能恢复草稿，旧版本不回填', () => {
    const storage = new MemoryStorage();
    saveDraft(createDraft(filledForm(), 3, 1000, 21), storage);
    expect(readDraft(storage, 21)?.step).toBe(2);
    expect(readDraft(storage, 22)).toBeNull();
    expect(readDraft(storage)).toBeNull();
    storage.setItem('travel:planner-draft:v1', JSON.stringify(filledForm()));
    clearDraft(storage);
    expect(storage.getItem('travel:planner-draft:v1')).toBeNull();
  });

  it('旧草稿清除提示只触发一次，带参数的链接和额外资料不写入新草稿', () => {
    const storage = new MemoryStorage();
    const link = 'https://example.org/share?token=PRIVATE_LINK';
    const appointment = {
      title: link,
      day: 1,
      start: '10:00',
      end: '11:00',
      source: 'PRIVATE_SOURCE',
    };
    storage.setItem('travel:planner-draft:v1', JSON.stringify(filledForm()));
    saveDraft(
      createDraft({ ...filledForm(), notes: link, locked: link, appointments: [appointment] }, 2),
      storage,
    );
    expect(removeLegacyDraft(storage)).toBe(true);
    expect(removeLegacyDraft(storage)).toBe(false);
    expect(storage.getItem(DRAFT_STORAGE_KEY)).not.toMatch(/PRIVATE_LINK|PRIVATE_SOURCE/);
    expect(readDraft(storage)?.form.destination).toBe('上海');
  });

  it('清除后读不到草稿', () => {
    const storage = new MemoryStorage();
    saveDraft(createDraft(filledForm(), 1), storage);
    clearDraft(storage);
    expect(readDraft(storage)).toBeNull();
  });

  it('坏 JSON / 版本不符 / 字段缺失都返回 null，不把半截数据当草稿', () => {
    const storage = new MemoryStorage();
    const bad: string[] = [
      '{not json',
      'null',
      '[]',
      JSON.stringify({ version: 99, step: 1, updatedAt: 1, form: filledForm() }),
      JSON.stringify({ version: DRAFT_VERSION, step: 4, updatedAt: 1, form: filledForm() }),
      JSON.stringify({ version: DRAFT_VERSION, step: 1, updatedAt: '昨天', form: filledForm() }),
      // 字段缺失：只有 destination
      JSON.stringify({
        version: DRAFT_VERSION,
        step: 1,
        updatedAt: 1,
        form: { destination: '上海' },
      }),
      // 旧草稿没有 origin 字段（出发地上线前保存的草稿）：按坏草稿拒绝
      JSON.stringify({
        version: DRAFT_VERSION,
        step: 1,
        updatedAt: 1,
        form: { ...filledForm(), origin: undefined },
      }),
      // 字段类型不对：interests 应为数组
      JSON.stringify({
        version: DRAFT_VERSION,
        step: 1,
        updatedAt: 1,
        form: { ...filledForm(), interests: '当地美食' },
      }),
      // 原型链上的 key 不能冒充合法同伴类型
      JSON.stringify({
        version: DRAFT_VERSION,
        step: 1,
        updatedAt: 1,
        form: { ...filledForm(), companion: 'toString' },
      }),
    ];
    for (const raw of bad) {
      storage.setItem(DRAFT_STORAGE_KEY, raw);
      expect(readDraft(storage), raw).toBeNull();
    }
  });

  it('存储不可用时不抛异常：写成 false、读取 null、清除静默', () => {
    expect(saveDraft(createDraft(filledForm(), 1), brokenStorage)).toBe(false);
    expect(readDraft(brokenStorage)).toBeNull();
    expect(() => clearDraft(brokenStorage)).not.toThrow();
  });

  it('空表单不算可用草稿，填过内容或进过第 2 步才算', () => {
    expect(hasRequirementInput(emptyPlanForm())).toBe(false);
    expect(hasRequirementInput(filledForm())).toBe(true);
    // 出发地也算用户输入：只有它非空时就值得存草稿
    expect(hasRequirementInput({ ...emptyPlanForm(), origin: '上海' })).toBe(true);

    expect(isDraftUsable(null)).toBe(false);
    expect(isDraftUsable(createDraft(emptyPlanForm(), 1))).toBe(false);
    expect(isDraftUsable(createDraft(filledForm(), 1))).toBe(true);
    expect(isDraftUsable(createDraft(emptyPlanForm(), 2))).toBe(true);
  });
});

describe('planDraft · 步骤推进与门禁', () => {
  it('三步顺序固定，前进/回退在两端夹住', () => {
    expect(PLANNER_STEPS).toEqual([1, 2, 3]);
    expect(nextStep(1)).toBe(2);
    expect(nextStep(2)).toBe(3);
    expect(nextStep(3)).toBe(3);
    expect(prevStep(1)).toBe(1);
    expect(prevStep(2)).toBe(1);
    expect(prevStep(3)).toBe(2);
  });

  it('第 1 步：目的地与出行时间都填了才放行', () => {
    const form = emptyPlanForm();
    expect(stepIssue(1, form)).toBe('先填写目的地');

    form.destination = '上海';
    expect(stepIssue(1, form)).toBe('请填写出行时间');
    expect(hasPlanTime(form)).toBe(false);

    form.days = 3;
    expect(hasPlanTime(form)).toBe(true);
    expect(stepIssue(1, form)).toBeNull();

    // 用具体日期同样算填了时间
    const withDates: PlanFormState = {
      ...emptyPlanForm(),
      destination: '上海',
      startDate: '2026-11-21',
      endDate: '2026-11-23',
    };
    expect(hasPlanTime(withDates)).toBe(true);
    expect(stepIssue(1, withDates)).toBeNull();
  });

  it('第 1 步：同行人数为 0 时不能继续', () => {
    const form: PlanFormState = { ...emptyPlanForm(), destination: '上海', days: 2, adults: 0 };
    expect(stepIssue(1, form)).toBe('请填写同行人数');
  });

  it('第 2 步：攻略模式必须有正文，从零规划可整段留空', () => {
    const guidesForm: PlanFormState = { ...emptyPlanForm(), destination: '上海', days: 2 };
    expect(hasGuideContent(guidesForm)).toBe(false);
    expect(stepIssue(2, guidesForm)).toContain('攻略正文');

    guidesForm.guides = [{ title: '', content: '第一天外滩' }];
    expect(hasGuideContent(guidesForm)).toBe(true);
    expect(stepIssue(2, guidesForm)).toBeNull();

    const scratchForm: PlanFormState = {
      ...emptyPlanForm(),
      mode: 'scratch',
      destination: '上海',
      days: 2,
    };
    expect(stepIssue(2, scratchForm)).toBeNull();
  });

  it('第 3 步重新校验恢复的草稿和未解决的冲突', () => {
    expect(stepIssue(3, emptyPlanForm())).toBe('先填写目的地');
    expect(stepIssue(3, { ...filledForm(), notes: '四人同行' })).toContain('核对');
    expect(stepIssue(3, filledForm())).toBeNull();
  });
});
