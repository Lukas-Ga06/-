// @vitest-environment happy-dom
import { afterEach, describe, expect, it } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import ExternalProviderStatus from './index';
import type { ProviderStatus } from '../../types/transport';

afterEach(cleanup);

function provider(patch: Partial<ProviderStatus> = {}): ProviderStatus {
  return { provider: 'train', status: 'available', hint: null, ...patch };
}

describe('ExternalProviderStatus', () => {
  it('没有状态行时整块不渲染', () => {
    const { container } = render(<ExternalProviderStatus providers={[]} />);
    expect(container.firstChild).toBeNull();
  });

  it('逐行渲染 provider、状态词表文案与后端 hint', () => {
    render(
      <ExternalProviderStatus
        providers={[
          provider({ provider: 'train', status: 'available' }),
          provider({ provider: 'driving', status: 'unavailable', hint: '高德限流' }),
        ]}
        queriedAt={new Date(2026, 11, 20, 9, 5).toISOString()}
      />,
    );

    expect(screen.getByTestId('provider-status')).toBeTruthy();
    expect(screen.getByText('火车')).toBeTruthy();
    expect(screen.getByText('已查询')).toBeTruthy();
    expect(screen.getByText('本次已从真实数据源取回结果')).toBeTruthy();

    expect(screen.getByText('自驾')).toBeTruthy();
    expect(screen.getByText('不可用')).toBeTruthy();
    expect(screen.getByText('高德限流')).toBeTruthy();

    expect(screen.getByText('查询于 12-20 09:05')).toBeTruthy();
  });

  it('后端没有 hint 时用状态本身的兜底说明，不显示空白', () => {
    render(<ExternalProviderStatus providers={[provider({ status: 'not_called' })]} />);

    expect(screen.getByText('本次未调用')).toBeTruthy();
    expect(screen.getByText('数据源已配置，但这次没有发起查询')).toBeTruthy();
  });

  it('未知状态显示「状态未知」，不猜成功或失败', () => {
    render(<ExternalProviderStatus providers={[provider({ status: 'unknown_state' })]} />);

    expect(screen.getByText('状态未知')).toBeTruthy();
    expect(screen.getByText('后端未上报可识别的状态')).toBeTruthy();
    expect(screen.queryByText('已查询')).toBeNull();
  });

  it('查询时间缺失或非法时不渲染时效，不拿当前时间顶替', () => {
    const missing = render(<ExternalProviderStatus providers={[provider()]} queriedAt={null} />);
    expect(missing.container.textContent).not.toContain('查询于');
    cleanup();

    const invalid = render(
      <ExternalProviderStatus providers={[provider()]} queriedAt="not-a-date" />,
    );
    expect(invalid.container.textContent).not.toContain('查询于');
  });

  it('写明口径：未调用不等于可用、无结果不是失败', () => {
    render(<ExternalProviderStatus providers={[provider()]} />);
    expect(screen.getByTestId('provider-status').textContent).toContain(
      '未调用不等于可用，无结果也不是失败',
    );
  });
});
