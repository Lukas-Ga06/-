import { describe, expect, it } from 'vitest';
import {
  describeVerification,
  formatLlmCapability,
  formatRouteCapability,
  formatStatusTimestamp,
  mcpDailyQuotaRows,
  runtimeTimelineRows,
} from './systemStatus';

/**
 * P2/P5 的用户可见面：配置态 ≠ 可用态。
 * 这些用例锁住口径——「已配置但没验证」绝不能显示成「已验证/真实路径」。
 */
describe('运行能力自检展示口径', () => {
  describe('路线规划', () => {
    it('未配置：如实说明本地估算，不说真实路径', () => {
      const view = formatRouteCapability({
        amapConfigured: false,
        routeConfigured: false,
        amapVerified: false,
        routeProvider: 'estimated',
        routeLastError: null,
        routeHint: '路线为本地距离估算（未配置 AMAP_KEY / 高德 MCP）',
      });
      expect(view.state).toBe('unconfigured');
      expect(view.label).toBe('未配置');
      expect(view.actual).toBe('本地距离估算');
      expect(view.detail).toContain('本地距离估算');
      expect(view.detail).not.toContain('使用高德真实路径');
    });

    it('已配置但最近调用失败：显示「已配置但尚未验证/最近调用失败」+ 失败原因，不宣称真实路径', () => {
      const view = formatRouteCapability({
        amapConfigured: true,
        routeConfigured: true,
        amapVerified: false,
        routeProvider: 'estimated',
        routeLastError: 'status=0 infocode=10001 INVALID_USER_KEY',
        routeHint: '高德已配置但最近一次真实调用失败：当前路线为本地估算',
      });
      expect(view.state).toBe('configured-unverified');
      expect(view.label).toBe('已配置未验证');
      expect(view.detail).toContain('已配置但尚未验证/最近调用失败');
      expect(view.detail).toContain('10001');
      expect(view.actual).toBe('本地距离估算');
      expect(view.actual).not.toContain('真实路径');
      expect(view.detail).not.toContain('使用高德真实路径');
    });

    it('已验证：只有最近一次真实调用成功才显示真实路径', () => {
      const view = formatRouteCapability({
        amapConfigured: true,
        routeConfigured: true,
        amapVerified: true,
        routeProvider: 'amap',
        routeLastError: null,
        routeHint: '路线使用高德真实路径规划（打车费用仍为本地估算）',
      });
      expect(view.state).toBe('verified');
      expect(view.label).toBe('已验证');
      expect(view.actual).toBe('高德真实路径');
    });

    it('旧后端没有 routeConfigured/amapVerified：按「配置了但无法确认」展示，不冒充已验证', () => {
      const view = formatRouteCapability({
        amapConfigured: true,
        geoProvider: 'amap',
        geoHint: '高德 Web 服务已配置',
        timezone: 'Asia/Shanghai',
      } as any);
      expect(view.state).toBe('configured-unknown');
      expect(view.label).toContain('未上报验证状态');
      expect(view.label).not.toBe('已验证');
      expect(view.detail).toContain('无法确认真实路径是否可用');
    });
  });

  describe('大模型', () => {
    it('未配置：规则引擎', () => {
      const view = formatLlmCapability({
        llmConfigured: false,
        llmHint: '未配置 LLM_API_KEY：当前为规则引擎模式',
        llmModel: null,
      });
      expect(view.state).toBe('unconfigured');
      expect(view.actual).toBe('规则引擎');
      expect(view.detail).toContain('规则引擎');
    });

    it('已配置但最近调用失败：不显示「已接入/在线」', () => {
      const view = formatLlmCapability({
        llmConfigured: true,
        llmVerified: false,
        llmModel: 'deepseek-chat',
        llmHint: '已接入大模型',
      });
      expect(view.state).toBe('configured-unverified');
      expect(view.label).toBe('已配置未验证');
      expect(view.actual).toContain('降级');
      expect(view.detail).toContain('最近一次真实调用失败');
      expect(view.detail).not.toContain('在线');
    });

    it('已验证：最近调用成功才显示在线', () => {
      const view = formatLlmCapability({
        llmConfigured: true,
        llmVerified: true,
        llmModel: 'deepseek-chat',
        llmHint: '已接入大模型',
      });
      expect(view.state).toBe('verified');
      expect(view.actual).toBe('大模型在线');
    });

    it('旧后端缺 llmVerified：按「已配置但无法确认」展示', () => {
      const view = formatLlmCapability({
        llmConfigured: true,
        llmHint: '已接入大模型',
        llmModel: 'deepseek-chat',
      });
      expect(view.state).toBe('configured-unknown');
      expect(view.label).not.toBe('已验证');
      expect(view.detail).toContain('无法确认最近调用是否成功');
    });
  });
});

/**
 * 最近一次真实验证的时间：后端只做加法，前端不许把「从未发生 / 未上报」渲染成某个具体时间。
 */
describe('最近一次真实验证时间', () => {
  describe('formatStatusTimestamp', () => {
    it('带偏移的 ISO-8601 渲染成可读文本，保留服务端偏移（不做时区换算）', () => {
      expect(formatStatusTimestamp('2026-11-27T21:55:02+08:00')).toBe(
        '2026-11-27 21:55:02 (+08:00)',
      );
      // 毫秒/纳秒不进展示：状态页只到秒
      expect(formatStatusTimestamp('2026-11-27T21:55:02.123456+08:00')).toBe(
        '2026-11-27 21:55:02 (+08:00)',
      );
      expect(formatStatusTimestamp('2026-11-27T13:55:02Z')).toBe('2026-11-27 13:55:02 (UTC)');
      expect(formatStatusTimestamp('2026-11-27T13:55:02-05:00')).toBe(
        '2026-11-27 13:55:02 (-05:00)',
      );
    });

    it('null / undefined 保持 null：从未发生不能变成一个时间', () => {
      expect(formatStatusTimestamp(null)).toBeNull();
      expect(formatStatusTimestamp(undefined)).toBeNull();
      expect(formatStatusTimestamp('   ')).toBeNull();
    });

    it('不是预期格式的非空值原样显示（不隐藏后端给的事实，也不猜）', () => {
      expect(formatStatusTimestamp('刚刚')).toBe('刚刚');
    });
  });

  describe('describeVerification', () => {
    it('两个都没发生：明确说尚无记录，不写「正常」', () => {
      expect(describeVerification(null, null)).toBe('尚无真实验证记录');
    });

    it('成功与失败各自独立展示', () => {
      expect(describeVerification('2026-11-27 21:55:02 (+08:00)', null)).toBe(
        '最近成功 2026-11-27 21:55:02 (+08:00)',
      );
      expect(describeVerification(null, '2026-11-27 22:05:02 (+08:00)')).toBe(
        '最近失败 2026-11-27 22:05:02 (+08:00)',
      );
      expect(
        describeVerification('2026-11-27 21:55:02 (+08:00)', '2026-11-27 22:05:02 (+08:00)'),
      ).toBe('最近成功 2026-11-27 21:55:02 (+08:00) · 最近失败 2026-11-27 22:05:02 (+08:00)');
    });
  });

  describe('runtimeTimelineRows', () => {
    it('LLM / 高德 / 天气 / 每个 MCP server 各一行，null 表示从未发生', () => {
      const rows = runtimeTimelineRows({
        llmLastVerifiedAt: '2026-11-27T21:55:02+08:00',
        llmLastFailureAt: null,
        amapLastVerifiedAt: null,
        amapLastFailureAt: '2026-11-27T20:00:00+08:00',
        weatherLastVerifiedAt: '2026-11-27T21:00:00+08:00',
        weatherLastFailureAt: null,
        mcpServers: [
          { name: 'amap', lastVerifiedAt: '2026-11-27T21:10:00+08:00', lastFailureAt: null },
          { name: 'flaky', lastVerifiedAt: null, lastFailureAt: '2026-11-27T21:20:00+08:00' },
        ],
      });

      expect(rows.map((row) => row.key)).toEqual([
        'llm',
        'route',
        'weather',
        'mcp:amap',
        'mcp:flaky',
      ]);
      expect(rows[0].detail).toBe('最近成功 2026-11-27 21:55:02 (+08:00)');
      // 只有失败记录时不许编一个成功时间出来
      expect(rows[1].verifiedAt).toBeNull();
      expect(rows[1].detail).toBe('最近失败 2026-11-27 20:00:00 (+08:00)');
      expect(rows[3].label).toBe('MCP · amap');
      expect(rows[4].detail).toBe('最近失败 2026-11-27 21:20:00 (+08:00)');
    });

    it('字段为 null（后端明确说从未发生）也产出这一行，文案是「尚无真实验证记录」', () => {
      const rows = runtimeTimelineRows({
        llmLastVerifiedAt: null,
        llmLastFailureAt: null,
      });

      expect(rows).toHaveLength(1);
      expect(rows[0].key).toBe('llm');
      expect(rows[0].detail).toBe('尚无真实验证记录');
    });

    it('旧后端完全没有这些字段：返回空数组（不把「未上报」说成「从未验证」）', () => {
      expect(runtimeTimelineRows({})).toEqual([]);
      expect(runtimeTimelineRows(null)).toEqual([]);
      expect(runtimeTimelineRows(undefined)).toEqual([]);
    });

    it('MCP server 没有名字时用稳定的占位名，不产出重复 key', () => {
      const rows = runtimeTimelineRows({
        mcpServers: [{ lastVerifiedAt: '2026-11-27T21:10:00+08:00' }],
      });

      expect(rows.map((row) => row.key)).toEqual(['mcp:unnamed']);
    });
  });

  describe('mcpDailyQuotaRows', () => {
    it('只产出配置了日配额的 server，字段口径与后端一致', () => {
      const rows = mcpDailyQuotaRows({
        mcpServers: [
          { name: 'variflight', callsToday: 12, maxCallsPerDay: 40 },
          { name: 'amap', callsToday: null, maxCallsPerDay: null },
          { name: 'free', callsToday: 7 },
        ],
      });

      expect(rows).toEqual([
        { key: 'mcp:variflight', label: 'MCP · variflight', used: 12, limit: 40, exhausted: false },
      ]);
    });

    it('今日额度用完时标记 exhausted，由调用方明确提示次日恢复', () => {
      const rows = mcpDailyQuotaRows({
        mcpServers: [{ name: 'search', callsToday: 40, maxCallsPerDay: 40 }],
      });

      expect(rows[0].exhausted).toBe(true);
    });

    it('未配置（null/0/缺失）不产出：0 表示不限，不能画成 0 / 0', () => {
      expect(
        mcpDailyQuotaRows({
          mcpServers: [{ name: 'a', callsToday: 0, maxCallsPerDay: 0 }, { name: 'b' }],
        }),
      ).toEqual([]);
      expect(mcpDailyQuotaRows({})).toEqual([]);
      expect(mcpDailyQuotaRows(null)).toEqual([]);
    });

    it('没有名字时用 unnamed，与时间轴的 mcp:<server> key 一致', () => {
      const rows = mcpDailyQuotaRows({ mcpServers: [{ callsToday: 1, maxCallsPerDay: 5 }] });

      expect(rows.map((row) => row.key)).toEqual(['mcp:unnamed']);
    });
  });
});
