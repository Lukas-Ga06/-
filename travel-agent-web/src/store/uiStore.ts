import { create } from 'zustand';
import type { SelectedElement } from '../types/agent';
import { registerSessionCleanup } from './sessionCleanup';

/** 全局 AI 抽屉的上下文：由所在页面/路由注入，不新建第二套对话状态 */
export interface AssistantContext {
  tripId?: number | null;
  /** 足迹页按城市追问时带上城市名 */
  city?: string | null;
  footprintId?: number | null;
  /** 抽屉头部展示的一句话上下文（例如「杭州 · 第 2 天」） */
  label?: string | null;
}

/** 待发送给 AI 的一次请求（首页输入框、/assistant?q=、城市抽屉追问共用） */
export interface AssistantRequest {
  id: number;
  message: string;
  tripId?: number | null;
  currentDay?: number;
  selectedElement?: SelectedElement | null;
}

interface UIState {
  selectedDay: number;
  selectedElement: SelectedElement | null;
  remindersOpen: boolean;
  assistantOpen: boolean;
  assistantContext: AssistantContext;
  assistantRequest: AssistantRequest | null;
  setSelectedDay: (day: number) => void;
  setSelectedElement: (el: SelectedElement | null) => void;
  setRemindersOpen: (open: boolean) => void;
  openAssistant: (context?: AssistantContext) => void;
  setAssistantContext: (context: AssistantContext) => void;
  closeAssistant: () => void;
  askAssistant: (request: Omit<AssistantRequest, 'id'>) => void;
  consumeAssistantRequest: (id: number) => void;
  /** 登出 / 换账号：把跨页面的选中上下文归位（选中项属于上一个人的行程） */
  reset: () => void;
}

let requestSeq = 0;

const INITIAL = {
  selectedDay: 1,
  selectedElement: null,
  remindersOpen: false,
  assistantOpen: false,
  assistantContext: {} as AssistantContext,
  assistantRequest: null as AssistantRequest | null,
};

export const useUIStore = create<UIState>()((set, get) => ({
  ...INITIAL,
  setSelectedDay: (day) => set({ selectedDay: day }),
  setSelectedElement: (el) => set({ selectedElement: el }),
  setRemindersOpen: (open) => set({ remindersOpen: open }),
  openAssistant: (context) =>
    set((s) => ({
      assistantOpen: true,
      // 只覆盖本次显式给到的键：从足迹页带着城市打开后，再点全局按钮不该把城市清掉
      assistantContext: context ? { ...s.assistantContext, ...context } : s.assistantContext,
    })),
  setAssistantContext: (context) => set({ assistantContext: context }),
  closeAssistant: () => set({ assistantOpen: false }),
  askAssistant: (request) => {
    requestSeq += 1;
    set({
      assistantOpen: true,
      assistantRequest: { ...request, id: requestSeq },
    });
  },
  consumeAssistantRequest: (id) => {
    // 只消费当前那一条：发送期间又来了新请求时，不能被旧请求的回调清掉
    if (get().assistantRequest?.id === id) {
      set({ assistantRequest: null });
    }
  },
  reset: () => {
    requestSeq += 1;
    set(INITIAL);
  },
}));

// 登出清理：登记给 sessionCleanup 统一触发（首屏不静态依赖选中上下文）。
registerSessionCleanup(() => useUIStore.getState().reset());
