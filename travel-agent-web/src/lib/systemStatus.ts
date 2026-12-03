import type { SystemStatus } from '../api/assistant';

/**
 * 运行能力自检的展示口径（V2.2 P2/P5）。
 *
 * 后端把「配置了」和「最近一次真实调用成功」拆成两组字段：
 * - LLM：`llmConfigured` / `llmVerified`
 * - 路线：`routeConfigured`（或旧字段 `amapConfigured`）/ `amapVerified` / `routeLastError`
 *
 * 前端只做一件事：**绝不把「配置了」画成「可用」**。
 * 旧后端没有 verified 字段时，状态是「已配置但无法确认」，而不是「已验证」。
 *
 * 时间戳（`*LastVerifiedAt` / `*LastFailureAt`）接着回答「最近一次真实验证发生在什么时候」：
 * null = 真的从未发生，字段缺失 = 旧后端未上报；两者都不许被渲染成某个具体时间。
 */

export type CapabilityState =
  'unconfigured' | 'configured-unknown' | 'configured-unverified' | 'verified';

export interface CapabilityView {
  state: CapabilityState;
  /** 短标签，直接放进 <Tag> */
  label: string;
  /** antd Tag 颜色 */
  tagColor: string;
  /** 一行如实说明（含失败原因） */
  detail: string;
  /** 面向用户的「当前实际口径」，例如 真实路径 / 本地估算 */
  actual: string;
}

type LlmFields = Pick<SystemStatus, 'llmConfigured' | 'llmVerified' | 'llmModel' | 'llmHint'>;
type RouteFields = Pick<
  SystemStatus,
  | 'amapConfigured'
  | 'routeConfigured'
  | 'amapVerified'
  | 'routeLastError'
  | 'routeProvider'
  | 'routeHint'
>;

const NOT_VERIFIED_LABEL = '已配置未验证';

/** 大模型：未配置 / 已配置未验证 / 已验证 */
export function formatLlmCapability(status: LlmFields | null | undefined): CapabilityView {
  if (!status || status.llmConfigured !== true) {
    return {
      state: 'unconfigured',
      label: '未配置',
      tagColor: 'default',
      detail: status?.llmHint ?? '未配置 LLM_API_KEY：当前按规则引擎运行',
      actual: '规则引擎',
    };
  }
  const model = status.llmModel ? `（${status.llmModel}）` : '';
  if (status.llmVerified === true) {
    return {
      state: 'verified',
      label: '已验证',
      tagColor: 'green',
      detail: `最近一次真实模型调用成功${model}`,
      actual: '大模型在线',
    };
  }
  if (status.llmVerified === false) {
    return {
      state: 'configured-unverified',
      label: NOT_VERIFIED_LABEL,
      tagColor: 'orange',
      detail: `已配置 LLM_API_KEY，但最近一次真实调用失败：当前按规则引擎降级${model}`,
      actual: '规则引擎（已降级）',
    };
  }
  return {
    state: 'configured-unknown',
    label: '已配置（未上报验证状态）',
    tagColor: 'blue',
    detail: `已配置 LLM_API_KEY，但后端未上报 llmVerified（旧版本），无法确认最近调用是否成功${model}`,
    actual: '无法确认（按配置展示）',
  };
}

/** 路线规划：未配置 / 已配置未验证 / 已验证；只有 verified 才允许说「真实路径」 */
export function formatRouteCapability(status: RouteFields | null | undefined): CapabilityView {
  // 向后兼容：旧后端只有 amapConfigured，没有 routeConfigured
  const configured = status?.routeConfigured ?? status?.amapConfigured === true;
  const provider = status?.routeProvider ?? (configured ? 'amap' : 'estimated');
  const verified = status?.amapVerified === true;
  const lastError = status?.routeLastError?.trim();

  if (!configured) {
    return {
      state: 'unconfigured',
      label: '未配置',
      tagColor: 'default',
      detail: status?.routeHint ?? '未配置 AMAP_KEY / 高德 MCP：路线为本地距离估算',
      actual: '本地距离估算',
    };
  }
  if (verified && provider === 'amap') {
    return {
      state: 'verified',
      label: '已验证',
      tagColor: 'green',
      detail: status?.routeHint ?? '已配置高德 Key，且最近一次真实路径调用成功',
      actual: '高德真实路径',
    };
  }
  if (status?.amapVerified === false) {
    return {
      state: 'configured-unverified',
      label: NOT_VERIFIED_LABEL,
      tagColor: 'orange',
      detail: `已配置但尚未验证/最近调用失败${lastError ? `：${lastError}` : ''}。当前路线为本地估算`,
      actual: '本地距离估算',
    };
  }
  return {
    state: 'configured-unknown',
    label: '已配置（未上报验证状态）',
    tagColor: 'blue',
    detail: `已配置高德 Key，但后端未上报 amapVerified（旧版本），无法确认真实路径是否可用；当前口径为 ${
      provider === 'amap' ? '高德真实路径' : '本地估算'
    }`,
    actual: provider === 'amap' ? '高德真实路径（未验证）' : '本地距离估算',
  };
}

/* ==================== MCP 每日配额进度 ==================== */

/** MCP server 行里与每日配额相关的部分 */
export interface McpDailyQuotaRow {
  name?: string;
  callsToday?: number | null;
  maxCallsPerDay?: number | null;
}

/** 一行「今日 x / y」进度；exhausted 表示今日额度已用完（会被治理闸门拒绝到次日） */
export interface McpQuotaProgress {
  /** 稳定 key（与时间轴用同一套命名）：mcp:<server> */
  key: string;
  label: string;
  used: number;
  limit: number;
  exhausted: boolean;
}

/**
 * 每个**配置了每日配额**的 MCP server 一行进度。
 *
 * 未配置日配额时后端返回 null（不是 0）：0 在这里的含义是「不限」，不能画成「今日 0 / 0」；
 * 字段缺失（旧后端）同样不产出这一行——不拿「未上报」冒充「已用完」。
 */
export function mcpDailyQuotaRows(
  status: { mcpServers?: readonly McpDailyQuotaRow[] | null } | null | undefined,
): McpQuotaProgress[] {
  const rows: McpQuotaProgress[] = [];
  for (const server of status?.mcpServers ?? []) {
    const limit = server.maxCallsPerDay;
    const used = server.callsToday;
    if (typeof limit !== 'number' || !Number.isFinite(limit) || limit <= 0) continue;
    if (typeof used !== 'number' || !Number.isFinite(used)) continue;
    const name = server.name?.trim() || 'unnamed';
    rows.push({
      key: `mcp:${name}`,
      label: `MCP · ${name}`,
      used,
      limit,
      exhausted: used >= limit,
    });
  }
  return rows;
}

/* ==================== 最近一次真实验证的时间 ==================== */

/**
 * 运行态时间戳字段（`/api/system/status` 的加法字段）。
 *
 * - ISO-8601 带时区偏移，例 `2026-11-27T21:55:02+08:00`；
 * - `null` = 真的从未发生（不拿 1970 / 当前时间伪装）；
 * - 字段缺失（旧后端）= `undefined`：整块不渲染，既不显示成「从未验证」，也不编一个时间。
 */
export interface RuntimeTimestampFields {
  llmLastVerifiedAt?: string | null;
  llmLastFailureAt?: string | null;
  amapLastVerifiedAt?: string | null;
  amapLastFailureAt?: string | null;
  weatherLastVerifiedAt?: string | null;
  weatherLastFailureAt?: string | null;
  mcpServers?: readonly McpServerRuntimeRow[] | null;
}

/** MCP server 行里与时间戳相关的部分（治理计数在别处消费，这里只关心时间） */
export interface McpServerRuntimeRow {
  name?: string;
  lastVerifiedAt?: string | null;
  lastFailureAt?: string | null;
}

export interface RuntimeTimeline {
  /** 稳定 key（用于 React key 与测试定位）：llm / route / weather / mcp:<server> */
  key: string;
  /** 展示名 */
  label: string;
  /** 最近一次成功的时间（已格式化）；从未发生为 null */
  verifiedAt: string | null;
  /** 最近一次失败的时间（已格式化）；从未发生为 null */
  failureAt: string | null;
  /** 一行可读结论（含「从未验证」「未上报」） */
  detail: string;
}

const ISO_OFFSET_RE = /^(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2}:\d{2})(?:\.\d+)?(Z|[+-]\d{2}:\d{2})$/;

/**
 * 把后端时间戳渲染成可读文本：`2026-11-27T21:55:02+08:00` → `2026-11-27 21:55:02 (+08:00)`。
 *
 * 不做时区换算：偏移由后端给出（服务端配置的时区），运维要拿它和日志逐字对齐；
 * 前端换算成浏览器本地时区反而会让「21:55 的服务端日志」和「13:55 的页面」对不上。
 * 不是预期格式的非空值原样返回——后端给的事实不隐藏，也不猜一个时间出来。
 */
export function formatStatusTimestamp(value: string | null | undefined): string | null {
  if (value === null || value === undefined) {
    return null;
  }
  const raw = value.trim();
  if (!raw) {
    return null;
  }
  const matched = ISO_OFFSET_RE.exec(raw);
  if (!matched) {
    return raw;
  }
  const [, date, time, zone] = matched;
  return `${date} ${time} (${zone === 'Z' ? 'UTC' : zone})`;
}

/** 两个时间合成一句：成功/失败各自独立，从未发生就说从未发生，不拿「正常」糊过去 */
export function describeVerification(verifiedAt: string | null, failureAt: string | null): string {
  const parts: string[] = [];
  if (verifiedAt) {
    parts.push(`最近成功 ${verifiedAt}`);
  }
  if (failureAt) {
    parts.push(`最近失败 ${failureAt}`);
  }
  return parts.length > 0 ? parts.join(' · ') : '尚无真实验证记录';
}

function timelineRow(
  key: string,
  label: string,
  verifiedRaw: string | null | undefined,
  failureRaw: string | null | undefined,
): RuntimeTimeline | null {
  // 旧后端两个字段都不上报：不产出这一行（而不是显示「从未验证」）
  if (verifiedRaw === undefined && failureRaw === undefined) {
    return null;
  }
  const verifiedAt = formatStatusTimestamp(verifiedRaw);
  const failureAt = formatStatusTimestamp(failureRaw);
  return { key, label, verifiedAt, failureAt, detail: describeVerification(verifiedAt, failureAt) };
}

/** 新后端才有的时间戳字段：一个都没有说明是旧后端响应 */
function hasTimestampFields(
  status: RuntimeTimestampFields | SystemStatus,
): status is RuntimeTimestampFields {
  return (
    'llmLastVerifiedAt' in status ||
    'amapLastVerifiedAt' in status ||
    'weatherLastVerifiedAt' in status ||
    'mcpServers' in status
  );
}

/**
 * 各运行态组件的「最近一次真实验证」时间行：LLM / 高德路线 / 天气 / 每个 MCP server。
 *
 * 入参既可以是 {@link SystemStatus}（`/api/system/status` 的既有响应类型），也可以是只带时间戳的
 * {@link RuntimeTimestampFields}：旧后端的响应里没有这些字段，此时返回空数组——调用方据此不渲染这一块，
 * 而不是把「未上报」说成「从未验证」。
 */
export function runtimeTimelineRows(
  status: RuntimeTimestampFields | SystemStatus | null | undefined,
): RuntimeTimeline[] {
  if (!status || !hasTimestampFields(status)) {
    return [];
  }
  const rows: (RuntimeTimeline | null)[] = [
    timelineRow('llm', '大模型', status.llmLastVerifiedAt, status.llmLastFailureAt),
    timelineRow('route', '高德路线', status.amapLastVerifiedAt, status.amapLastFailureAt),
    timelineRow('weather', '天气', status.weatherLastVerifiedAt, status.weatherLastFailureAt),
  ];
  for (const server of status.mcpServers ?? []) {
    const name = server.name?.trim() || 'unnamed';
    rows.push(
      timelineRow(`mcp:${name}`, `MCP · ${name}`, server.lastVerifiedAt, server.lastFailureAt),
    );
  }
  return rows.filter((row): row is RuntimeTimeline => row !== null);
}
