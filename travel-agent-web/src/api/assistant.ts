import { request } from './client';

// ---------- 日程（旅行域，保留） ----------
export interface ScheduleItem {
  id: number;
  title: string;
  date: string;
  time?: string | null;
  note?: string | null;
  done: boolean;
  /** NONE / DAILY / WEEKLY / MONTHLY */
  recurrence?: string | null;
  repeatUntil?: string | null;
  nextOccurrence?: string | null;
}

export const listSchedule = () => request<ScheduleItem[]>({ url: '/schedule' });
export const addSchedule = (data: {
  title: string;
  date: string;
  time?: string;
  note?: string;
  recurrence?: string;
  repeatUntil?: string;
}) => request<ScheduleItem>({ url: '/schedule', method: 'post', data });
export const toggleSchedule = (id: number) =>
  request<ScheduleItem>({ url: `/schedule/${id}/toggle`, method: 'post' });
export const deleteSchedule = (id: number) =>
  request<void>({ url: `/schedule/${id}`, method: 'delete' });

/** 单个 MCP server 的运行态行：治理计数、两道配额窗口与最近验证时间（旧后端不返回这些字段） */
export interface McpServerStatusRow {
  name?: string;
  connected?: boolean;
  toolCount?: number;
  calls?: number;
  failures?: number;
  rejected?: number;
  circuit?: string;
  /** 分钟窗口：未配置每分钟配额时两项为 null（不是 0 次调用） */
  callsThisMinute?: number | null;
  maxCallsPerMinute?: number | null;
  /** 自然日窗口：未配置每日配额时两项为 null（不是 0 次调用） */
  callsToday?: number | null;
  maxCallsPerDay?: number | null;
  lastVerifiedAt?: string | null;
  lastFailureAt?: string | null;
}

// ---------- 系统运行能力（设置页/运行自检共用） ----------
export interface SystemStatus {
  llmConfigured: boolean;
  /**
   * 最近一次真实 LLM 调用是否成功（V2.2 P5）。
   * 旧后端没有该字段：调用方必须按 undefined 处理，不能当成「已验证」。
   */
  llmVerified?: boolean;
  llmModel?: string | null;
  llmHint: string;
  amapConfigured: boolean;
  geoProvider: string;
  geoHint: string;
  timezone: string;
  /** 现行路线口径：amap | estimated（V2.2 FR-05） */
  routeProvider?: string;
  /** 是否配置了路线 Provider（后端 routeConfigured；旧后端缺省时回退 amapConfigured） */
  routeConfigured?: boolean;
  /** 最近一次真实路径调用是否成功（V2.2 P2）；旧后端缺省按 undefined 处理 */
  amapVerified?: boolean;
  /** 最近一次真实路径调用失败原因（含 infocode，不含 Key） */
  routeLastError?: string | null;
  routeHint?: string;
  /** 每日 LLM 配额：仅在配置了上限（>0）时返回 */
  llmQuotaUsed?: number;
  llmQuotaLimit?: number;
  /** MCP 外部数据源：启用状态、工具数与逐 server 运行态（旧后端不返回） */
  mcpEnabled?: boolean;
  mcpConnected?: boolean;
  mcpToolCount?: number;
  mcpServers?: McpServerStatusRow[] | null;
}

export const systemStatus = () => request<SystemStatus>({ url: '/system/status' });
