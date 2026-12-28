import { create } from 'zustand';
import { persist, createJSONStorage } from 'zustand/middleware';
import {
  cancelPlan,
  clearConversation,
  confirmPlan,
  streamAgentChat,
  streamAgentChatPost,
} from '../api/agent';
import type {
  AgentFocus,
  AgentResult,
  ChatMessage,
  ExecutionSummary,
  SelectedElement,
} from '../types/agent';
import type { TransportCompareResult } from '../types/transport';
import type { AlmanacInfo } from '../types/almanac';
import type { AgentStreamParams, ConversationMessageView } from '../api/agent';
import { stageText, type ActivityEvent } from './stageText';
import { parseTransportCompareResult } from '../lib/transport';
import { parseAlmanacInfo } from '../lib/almanac';
import { getErrorStatus } from '../api/client';
import { registerSessionCleanup } from './sessionCleanup';

export interface SendPayload {
  requestId?: string;
  planningInput?: AgentStreamParams['planningInput'];
  message: string;
  tripId?: number | null;
  currentDay?: number | null;
  selectedElement?: SelectedElement | null;
  mapCenter?: { lat: number; lng: number } | null;
  /** 会话标识：由 store 自动生成/复用，调用方无需传入 */
  conversationId?: string | null;
  /**
   * 传输通道：默认 GET（EventSource，消息走 URL，≤500 字）；
   * 'post' 走 fetch SSE（请求体，≤2 万字），携带 planningInput 时自动使用。
   */
  transport?: 'get' | 'post';
  /** 聊天记录里展示给用户看的文案；结构化提交时只展示简短摘要 */
  displayText?: string;
}

interface AgentState {
  messages: ChatMessage[];
  streaming: boolean;
  stage: string | null;
  /** NEED_CONFIRMATION 状态的方案，用于渲染 Diff 确认弹窗 */
  pendingConfirm: AgentResult | null;
  pendingRequest: SendPayload | null;
  /**
   * 本轮 `plan_update` / `confirmation` 事件里的交通对比：流式阶段先渲染对比卡，
   * 收尾后由结果自带的 `confirmation.transport` 接管（同一份数据，只保留一份状态）。
   * SSE 载荷是外部输入，解析不出核心字段时保持 null，不猜。
   */
  previewTransport: TransportCompareResult | null;
  /**
   * 本轮 `plan_update` / `confirmation` 事件里的出发日黄历：流式阶段先渲染黄历卡，
   * 收尾后由结果自带的 `confirmation.almanac` 接管（同一份数据，只保留一份状态）。
   * SSE 载荷是外部输入，缺公历 / 农历日期时保持 null，不猜。
   */
  previewAlmanac: AlmanacInfo | null;
  lastFocus: AgentFocus | null;
  /** 规划页确认后新建的行程 id，用于跳转 */
  committedTripId: number | null;
  /**
   * 会话作用域（阶段 C，§8.6）：`assistant` / `planner` / `trip:<id>`。
   * 不同作用域的消息、待确认方案与服务端会话标识互相隔离，切换回来能接着看原来的对话。
   */
  scope: string;
  /** 各作用域的服务端会话标识：同一作用域复用，跨作用域互不串记忆 */
  conversations: Record<string, string | null>;
  /**
   * 会话记忆标识：当前作用域的会话 id，sessionStorage 持久化，跨页面切换存活
   * （规划页 → 行程页同一对话）。reset() 只清界面消息、不动它；只有 newConversation() 才开新会话。
   */
  conversationId: string | null;
  /** 本轮运行的追踪标识（SSE run 事件下发，send 开始时清空） */
  currentRun: { runId: string } | null;
  /** 确认成功后的日程/预算/足迹同步执行结果；ChatPanel 据此渲染 ExecutionResultPanel */
  lastExecution: ExecutionSummary | null;
  /** Agent 过程事件（追加式时间线，窗口保留最近 40 条；send 开始时清空） */
  activity: ActivityEvent[];
  /**
   * 本轮的过程警告（服务端 error 事件）。语义是「有模块没过，但流还在跑」，
   * 因此既不终止流也不解锁输入；结果出来后与结论并列展示，避免无条件「成功」。
   */
  warnings: string[];
  send: (payload: SendPayload) => void;
  /** 切换会话作用域：保存当前作用域的对话，载入目标作用域的对话（阶段 C 会话隔离） */
  setScope: (scope: string) => void;
  /** 用户主动停止本轮生成：关闭连接、保留已获得的过程记录、立刻恢复输入 */
  abort: () => void;
  /**
   * 确认待确认方案。acknowledgeIssues=true 表示用户已显式接受未解决的高风险问题
   * （Batch 13）；缺省/false 时请求体与旧契约完全一致。
   */
  confirm: (acknowledgeIssues?: boolean) => Promise<AgentResult | null>;
  cancel: () => Promise<void>;
  regenerate: () => void;
  /** 刷新后用 planId 取回的方案重新挂起确认弹窗 */
  restorePending: (result: AgentResult) => void;
  reset: () => void;
  /**
   * 登出 / 换账号：彻底清空**所有作用域**的对话、在途流与服务端会话标识。
   * 与 reset() 的区别：reset 只清当前作用域界面，保留 conversationId 与其它作用域的快照
   * （跨页面续聊要用）；登出必须连快照与 conversations 一起抹掉，否则下一个登录的人
   * 在同一标签页里能看到上一个人的聊天与待确认方案。
   */
  clearSession: () => void;
  /** 显式开新会话：清消息 + 换 conversationId（同时清掉服务端该会话历史） */
  newConversation: () => void;
  /**
   * 继续一段历史会话（§8.6 / V21）：把服务端回填的消息装进当前作用域，并切换 conversationId。
   * 与 newConversation 对称：都作废在途流、清掉待确认方案与过程状态。
   *
   * conversationScope 是这段会话**服务端记录的**作用域；`trip:<id>` 表示它绑定在某个行程上，
   * resumeConversation 会据此设置 resumedTripId，让续聊的下一条消息仍然带上行程。
   */
  resumeConversation: (
    conversationId: string,
    messages: ConversationMessageView[],
    conversationScope?: string | null,
  ) => void;
  /**
   * 续聊恢复出来的行程绑定（V21）：非空时 send 会把它作为 tripId 发给服务端。
   * 离开该作用域 / 开新会话 / 用户自己带了 tripId 时清空。
   */
  resumedTripId: number | null;
  clearCommitted: () => void;
  /** 覆盖执行同步结果（重试成功后由 ChatPanel 回写，收到新 execution 前面板一直显示） */
  setLastExecution: (execution: ExecutionSummary | null) => void;
}

let closeFn: (() => void) | null = null;
let msgSeq = 0;
/** 流式请求序号：票据获取是异步的，用序号丢弃"已被 reset/新请求取代"的回调 */
let streamSeq = 0;

/** 默认作用域：/assistant 页面 */
export const DEFAULT_SCOPE = 'assistant';
/** 行程页作用域前缀：完整值形如 `trip:12`（与后端 AgentController.SCOPE_TRIP 一致） */
export const TRIP_SCOPE_PREFIX = 'trip:';

interface ScopeSnapshot {
  messages: ChatMessage[];
  conversationId: string | null;
  pendingConfirm: AgentResult | null;
  pendingRequest: SendPayload | null;
}

/**
 * 作用域对话快照（纯内存）：隔离不同页面的聊天上下文，避免「在行程 A 里说的话
 * 出现在行程 B 的助手面板里」。服务端历史仍按 conversationId 隔离，这里只是本地视图。
 * 不放 sessionStorage：刷新后界面本来就从空对话开始，服务端记忆由 conversations 恢复。
 */
const scopeCache = new Map<string, ScopeSnapshot>();

function nextId(): string {
  msgSeq += 1;
  return `m-${Date.now()}-${msgSeq}`;
}

function pushMessage(list: ChatMessage[], msg: ChatMessage): ChatMessage[] {
  return [...list, msg];
}

/** 过程时间线窗口：SSE 事件可能很密集，只保留最近 40 条 */
const ACTIVITY_WINDOW = 40;

function appendActivity(list: ActivityEvent[], event: string, data: any): ActivityEvent[] {
  const next: ActivityEvent[] = [...list, { event, data, time: Date.now() }];
  return next.length > ACTIVITY_WINDOW ? next.slice(next.length - ACTIVITY_WINDOW) : next;
}

/** 会话作用域里的行程 id（`trip:12` → 12）；不是行程作用域或格式不对时返回 null */
export function tripIdOfScope(scope?: string | null): number | null {
  if (!scope || !scope.startsWith(TRIP_SCOPE_PREFIX)) {
    return null;
  }
  const raw = scope.slice(TRIP_SCOPE_PREFIX.length);
  if (!/^\d{1,18}$/.test(raw)) {
    return null;
  }
  const value = Number(raw);
  return Number.isSafeInteger(value) && value > 0 ? value : null;
}

function newConversationId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `c-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

/**
 * 幂等键（P0-01）：一条命令一个，随本次连接生命周期固定。
 * EventSource 断线自动重连会复用同一个 URL（也就复用同一个 requestId），
 * 服务端按 (userId, requestId) 去重，保证备忘/日程/账单不会因为重连被写两次。
 */
export function newRequestId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `r-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

export const useAgentStore = create<AgentState>()(
  persist(
    (set, get) => ({
      messages: [],
      streaming: false,
      stage: null,
      pendingConfirm: null,
      pendingRequest: null,
      previewTransport: null,
      previewAlmanac: null,
      lastFocus: null,
      committedTripId: null,
      scope: DEFAULT_SCOPE,
      resumedTripId: null,
      conversations: {},
      conversationId: null,
      currentRun: null,
      lastExecution: null,
      activity: [],
      warnings: [],

      send: (payload) => {
        if (get().streaming || !payload.message.trim()) {
          return;
        }
        closeFn?.();
        closeFn = null;
        const seq = ++streamSeq;
        // 会话记忆：当前作用域首次发送时生成，之后一直复用（跨页面切换保持同一对话）
        const scope = get().scope;
        const conversationId = get().conversationId ?? newConversationId();
        if (conversationId !== get().conversationId) {
          set((s) => ({
            conversationId,
            conversations: { ...s.conversations, [scope]: conversationId },
          }));
        }
        const userMsg: ChatMessage = {
          id: nextId(),
          role: 'user',
          content: payload.displayText ?? payload.message,
          time: new Date().toISOString(),
        };
        set({
          messages: pushMessage(get().messages, userMsg),
          streaming: true,
          stage: '连接 Agent…',
          pendingConfirm: null,
          pendingRequest: null,
          previewTransport: null,
          previewAlmanac: null,
          currentRun: null,
          activity: [],
          warnings: [],
        });

        /**
         * 续聊回填（V21）：这段会话原本绑定在某个行程上，而当前页面没有自带 tripId
         * （典型场景：在助手页继续一段行程会话），就把绑定恢复回来，否则下一条消息会丢行程上下文。
         * 页面自己带了 tripId 时以页面为准 —— 用户此刻就在那个行程里，比历史绑定更可信。
         */
        const restoredTripId =
          payload.tripId ??
          (payload.planningInput ? undefined : (get().resumedTripId ?? undefined));
        const streamFn =
          payload.planningInput || payload.transport === 'post'
            ? streamAgentChatPost
            : streamAgentChat;
        /** 迟到的旧流回调一律丢弃：不让上一轮的结果串进当前会话（P0-02） */
        const stale = () => seq !== streamSeq;
        /** 本次命令的幂等键：整条连接（含自动重连）复用同一个值（P0-01） */
        const requestId = payload.requestId ?? newRequestId();
        streamFn(
          { ...payload, tripId: restoredTripId, conversationId, scope, requestId },
          {
            onEvent: (event, data) => {
              if (stale()) return;
              const text = stageText(event, data);
              if (text) set({ stage: text });
              if (event === 'focus' && data) {
                set({ lastFocus: data as AgentFocus });
              }
              if (event === 'run' && data?.runId) {
                // 本轮运行的追踪标识（V2.2 运行记录的锚点）
                set({ currentRun: { runId: String(data.runId) } });
              }
              // 交通对比：plan_update 与 confirmation 带的是同一份数据（后端没有对比时都不带），
              // 任一路径先到就先用；解析失败不覆盖已有值，避免半截载荷把卡片清空。
              if (event === 'plan_update' || event === 'confirmation') {
                const transport = parseTransportCompareResult(data?.transport);
                if (transport) set({ previewTransport: transport });
                // 黄历：与交通对比同源（同一份数据可能出现在任一事件里），解析失败不覆盖已有值
                const almanac = parseAlmanacInfo(data?.almanac);
                if (almanac) set({ previewAlmanac: almanac });
              }
              set((s) => ({ activity: appendActivity(s.activity, event, data) }));
            },
            onWarning: (warning) => {
              if (stale()) return;
              // 只登记，不结束本轮：真正的结论仍由随后的 complete 给出
              set((s) => ({
                warnings: s.warnings.includes(warning.message)
                  ? s.warnings
                  : [...s.warnings, warning.message],
                activity: appendActivity(s.activity, 'warning', warning),
              }));
            },
            onCancelled: (data) => {
              if (stale()) return;
              set((s) => ({
                streaming: false,
                stage: null,
                previewTransport: null,
                previewAlmanac: null,
                activity: appendActivity(s.activity, 'cancelled', data ?? {}),
              }));
            },
            onComplete: (result) => {
              if (stale()) return;
              const assistantMsg: ChatMessage = {
                id: nextId(),
                role: 'assistant',
                content: result.message || '（无返回内容）',
                time: new Date().toISOString(),
                // 方案的知识依据（P1）；旧后端/无引用时保持空数组，前端不编造
                citations: Array.isArray(result.citations) ? result.citations : [],
                // 结构化结果卡（阶段 C）：状态、影响范围、审核与来源由 ResultCard 渲染
                result,
              };
              set((s) => ({
                messages: pushMessage(s.messages, assistantMsg),
                streaming: false,
                stage: null,
                previewTransport: null,
                previewAlmanac: null,
                pendingConfirm: result.status === 'NEED_CONFIRMATION' ? result : null,
                pendingRequest: result.status === 'NEED_CONFIRMATION' ? payload : null,
                lastFocus: result.focus ?? s.lastFocus,
                committedTripId:
                  result.status === 'COMPLETED' && result.tripId && !payload.tripId
                    ? result.tripId
                    : s.committedTripId,
                activity: appendActivity(s.activity, 'complete', { status: result.status }),
              }));
            },
            onError: (errorText, reason) => {
              if (stale()) return;
              const errMsg: ChatMessage = {
                id: nextId(),
                role: 'assistant',
                content: `⚠ ${errorText}`,
                time: new Date().toISOString(),
                // 合成结果：让失败在结果卡里有明确的「失败 + 重试」语义，而不是一段红字
                result: { status: 'FAILED', message: errorText, failureCode: reason },
              };
              set((s) => ({
                messages: pushMessage(s.messages, errMsg),
                pendingRequest: payload.planningInput && !reason ? { ...payload, requestId } : null,
                streaming: false,
                stage: null,
                previewTransport: null,
                previewAlmanac: null,
                activity: appendActivity(s.activity, 'error', { message: errorText }),
              }));
            },
          },
        )
          .then((close) => {
            // reset / 新请求已经发生：直接关掉这条迟到的连接
            if (seq !== streamSeq) {
              close();
              return;
            }
            closeFn = close;
          })
          .catch((e: any) => {
            if (seq !== streamSeq) return;
            const errMsg: ChatMessage = {
              id: nextId(),
              role: 'assistant',
              content: `⚠ ${e?.message || '无法建立与 Agent 的连接'}`,
              time: new Date().toISOString(),
            };
            set((s) => ({
              messages: pushMessage(s.messages, errMsg),
              pendingRequest: payload.planningInput ? { ...payload, requestId } : null,
              streaming: false,
              stage: null,
              activity: appendActivity(s.activity, 'error', {
                message: e?.message || '无法建立与 Agent 的连接',
              }),
            }));
          });
      },

      abort: () => {
        if (!get().streaming) {
          return;
        }
        // 先自增序号：即使旧连接此刻还有排队中的回调，也一律按「迟到事件」丢弃
        streamSeq += 1;
        closeFn?.();
        closeFn = null;
        const runId = get().currentRun?.runId ?? null;
        const stopMsg: ChatMessage = {
          id: nextId(),
          role: 'assistant',
          content: '已停止生成。已获得的过程记录保留在运行详情里，你可以补充需求后重新发送。',
          time: new Date().toISOString(),
          // 合成结果：界面用「已停止」结果卡与普通回答区分（§10.1 cancelled 语义）
          result: {
            status: 'CANCELLED',
            message: '已停止生成。已获得的内容保留，补充需求后可以重新发送。',
          },
        };
        set((s) => ({
          messages: pushMessage(s.messages, stopMsg),
          streaming: false,
          stage: null,
          previewTransport: null,
          previewAlmanac: null,
          activity: appendActivity(s.activity, 'cancelled', { runId }),
        }));
      },

      setScope: (next) => {
        if (next === get().scope) {
          return;
        }
        const { scope, messages, conversationId, pendingConfirm, pendingRequest, conversations } =
          get();
        // 先存当前作用域，再切：来回切换时能接着看原来的对话
        scopeCache.set(scope, { messages, conversationId, pendingConfirm, pendingRequest });
        // 在途流必须丢弃：旧作用域的回调不能写进新作用域的对话
        streamSeq += 1;
        closeFn?.();
        closeFn = null;
        const cached = scopeCache.get(next);
        set({
          scope: next,
          messages: cached?.messages ?? [],
          pendingConfirm: cached?.pendingConfirm ?? null,
          pendingRequest: cached?.pendingRequest ?? null,
          conversationId: conversations[next] ?? null,
          // 续聊恢复的行程绑定属于上一个作用域，切走即失效
          resumedTripId: null,
          streaming: false,
          stage: null,
          previewTransport: null,
          previewAlmanac: null,
          lastFocus: null,
          committedTripId: null,
          currentRun: null,
          activity: [],
          warnings: [],
          lastExecution: null,
        });
      },

      confirm: async (acknowledgeIssues?: boolean) => {
        const pending = get().pendingConfirm;
        const planId = pending?.confirmation?.planId || pending?.planId;
        if (!pending || !planId || pending.failureCode === 'PLAN_INVALIDATED' || get().streaming) {
          return null;
        }
        const seq = streamSeq;
        const isCurrent = () => seq === streamSeq && get().pendingConfirm === pending;
        const invalidate = (message: string) => {
          const errMsg: ChatMessage = {
            id: nextId(),
            role: 'assistant',
            content: message,
            time: new Date().toISOString(),
          };
          set({
            messages: pushMessage(get().messages, errMsg),
            pendingConfirm: { ...pending, failureCode: 'PLAN_INVALIDATED', message },
            streaming: false,
            stage: null,
          });
        };
        set({ streaming: true, stage: '正在提交修改…' });
        try {
          // 内容指纹绑定（V2.2 FR-08）：把待确认方案自带的 contentHash 原样回传，
          // 后端据此校验"确认的就是你看到的这份内容"；旧方案没有指纹时走旧校验。
          const contentHash = pending?.confirmation?.contentHash;
          // 只有用户勾选「接受风险」时才带上 acknowledgeIssues，旧后端请求体零变化。
          const result = acknowledgeIssues
            ? await confirmPlan(planId, contentHash, true)
            : await confirmPlan(planId, contentHash);
          if (!isCurrent()) return null;
          if (result.failureCode === 'PLAN_INVALIDATED') {
            invalidate(result.message || '方案已失效，请重新生成。');
            return null;
          }
          const assistantMsg: ChatMessage = {
            id: nextId(),
            role: 'assistant',
            content: result.message || '已提交。',
            time: new Date().toISOString(),
          };
          set({
            messages: pushMessage(get().messages, assistantMsg),
            pendingConfirm: null,
            pendingRequest: null,
            streaming: false,
            stage: null,
            lastFocus: result.focus ?? get().lastFocus,
            committedTripId:
              result.status === 'COMPLETED' && result.tripId
                ? result.tripId
                : get().committedTripId,
            lastExecution: result.execution ?? null,
          });
          return result;
        } catch (error) {
          if (!isCurrent()) return null;
          const status = getErrorStatus(error);
          if (status === 409 || status === 404) {
            invalidate('方案的行程或确认状态已变化，本次提交未生效，请重新生成。');
            return null;
          }
          const errMsg: ChatMessage = {
            id: nextId(),
            role: 'assistant',
            content:
              error instanceof Error ? `⚠ 提交失败：${error.message}` : '⚠ 提交失败，请重试。',
            time: new Date().toISOString(),
          };
          set({ messages: pushMessage(get().messages, errMsg), streaming: false, stage: null });
          return null;
        }
      },

      regenerate: () => {
        const { pendingConfirm, pendingRequest, send } = get();
        if (pendingConfirm?.failureCode === 'PLAN_INVALIDATED' && pendingRequest) {
          send({ ...pendingRequest, requestId: undefined });
        }
      },

      cancel: async () => {
        const pending = get().pendingConfirm;
        const planId = pending?.confirmation?.planId || pending?.planId;
        if (!planId || pending?.failureCode === 'PLAN_INVALIDATED') {
          set({ pendingConfirm: null, pendingRequest: null });
          return;
        }
        set({ streaming: true, stage: '正在取消方案…' });
        try {
          const result = await cancelPlan(planId);
          const assistantMsg: ChatMessage = {
            id: nextId(),
            role: 'assistant',
            content: result.message || '已取消。',
            time: new Date().toISOString(),
          };
          // 只有服务端确认取消成功，才把方案从界面上摘掉（P1-07）
          set({
            pendingConfirm: null,
            pendingRequest: null,
            streaming: false,
            stage: null,
            messages: pushMessage(get().messages, assistantMsg),
          });
        } catch (e: any) {
          // 取消失败：方案必须留在原地，planId 不能丢，否则用户再也点不到它
          const errMsg: ChatMessage = {
            id: nextId(),
            role: 'assistant',
            content: `⚠ 取消失败：${e?.message || '网络错误'}。方案仍在等待确认，可以再试一次。`,
            time: new Date().toISOString(),
          };
          set({
            pendingConfirm: pending,
            streaming: false,
            stage: null,
            messages: pushMessage(get().messages, errMsg),
          });
        }
      },

      restorePending: (result) =>
        set({ pendingConfirm: result, pendingRequest: null, lastFocus: result.focus ?? null }),

      reset: () => {
        streamSeq += 1;
        closeFn?.();
        closeFn = null;
        // 清掉当前作用域的本地快照，避免下次切回来又看到刚清空的旧消息
        scopeCache.delete(get().scope);
        set({
          messages: [],
          streaming: false,
          stage: null,
          pendingConfirm: null,
          pendingRequest: null,
          previewTransport: null,
          previewAlmanac: null,
          lastFocus: null,
          committedTripId: null,
          currentRun: null,
          activity: [],
          warnings: [],
          lastExecution: null,
          resumedTripId: null,
        });
      },

      clearSession: () => {
        // 在途流必须先作废：旧请求的回调不能写进下一个用户的界面
        streamSeq += 1;
        closeFn?.();
        closeFn = null;
        scopeCache.clear();
        set({
          scope: DEFAULT_SCOPE,
          messages: [],
          streaming: false,
          stage: null,
          pendingConfirm: null,
          pendingRequest: null,
          previewTransport: null,
          previewAlmanac: null,
          lastFocus: null,
          committedTripId: null,
          currentRun: null,
          activity: [],
          warnings: [],
          lastExecution: null,
          resumedTripId: null,
          conversationId: null,
          conversations: {},
        });
      },

      newConversation: () => {
        const previous = get().conversationId;
        const scope = get().scope;
        const freshId = newConversationId();
        streamSeq += 1;
        closeFn?.();
        closeFn = null;
        scopeCache.delete(scope);
        set((s) => ({
          messages: [],
          streaming: false,
          stage: null,
          pendingConfirm: null,
          pendingRequest: null,
          previewTransport: null,
          previewAlmanac: null,
          lastFocus: null,
          committedTripId: null,
          currentRun: null,
          activity: [],
          warnings: [],
          lastExecution: null,
          resumedTripId: null,
          conversationId: freshId,
          conversations: { ...s.conversations, [scope]: freshId },
        }));
        if (previous) {
          // 服务端历史清理失败不影响本地开新会话（历史 7 天后也会被定期清理）
          Promise.resolve(clearConversation(previous)).catch(() => {});
        }
      },

      resumeConversation: (conversationId, messages, conversationScope) => {
        const scope = get().scope;
        // 在途流必须作废：旧会话的回调不能写进这段刚接上的历史里
        streamSeq += 1;
        closeFn?.();
        closeFn = null;
        const restored: ChatMessage[] = messages
          .filter((message) => message.content?.trim() !== '')
          .map((message) => ({
            id: nextId(),
            role: message.role === 'user' ? 'user' : 'assistant',
            content: message.content,
            // 服务端给的是 ISO 本地时间；缺省时用当前时间兜底（只用于展示）
            time: message.createdAt ?? new Date().toISOString(),
          }));
        scopeCache.set(scope, {
          messages: restored,
          conversationId,
          pendingConfirm: null,
          pendingRequest: null,
        });
        set((state) => ({
          messages: restored,
          conversationId,
          // 只有服务端明确记录了 trip:<id> 才恢复绑定；未绑定（null/存量会话）一律为空，
          // 绝不从文案里猜行程 id
          resumedTripId: tripIdOfScope(conversationScope),
          conversations: { ...state.conversations, [scope]: conversationId },
          streaming: false,
          stage: null,
          pendingConfirm: null,
          pendingRequest: null,
          previewTransport: null,
          previewAlmanac: null,
          lastFocus: null,
          committedTripId: null,
          currentRun: null,
          activity: [],
          warnings: [],
          lastExecution: null,
        }));
      },

      clearCommitted: () => set({ committedTripId: null }),

      setLastExecution: (execution) => set({ lastExecution: execution }),
    }),
    {
      name: 'travel-agent-conversation',
      // sessionStorage：跨页面切换（规划页 → 行程页）保持同一对话，关标签页即结束
      storage: createJSONStorage(() => sessionStorage),
      // 只持久化会话标识与作用域；消息是纯界面状态，不随标签页恢复
      partialize: (state) => ({ scope: state.scope, conversations: state.conversations }),
    },
  ),
);

// 登出清理：登记给 sessionCleanup 统一触发。若改成被它静态 import，
// 首屏会为了「登出时清对话」把整个会话层（SSE/接口/持久化）拉进主包。
registerSessionCleanup(() => useAgentStore.getState().clearSession());
