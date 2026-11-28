// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import AppShell from './AppShell';
import type { NavModule } from './AppShell';
import { useAuthStore } from '../store/authStore';

const api = vi.hoisted(() => ({ getMemoOpenCount: vi.fn(), signOut: vi.fn() }));

vi.mock('../api/memo', () => ({ getMemoOpenCount: api.getMemoOpenCount }));
vi.mock('../api/auth', () => ({ signOut: api.signOut }));
vi.mock('./ReminderBell', () => ({ default: () => <button type="button">提醒</button> }));

function renderShell(active: NavModule = 'home') {
  return render(
    <MemoryRouter>
      <AppShell active={active}>
        <div data-testid="page-body" />
      </AppShell>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  useAuthStore.setState({
    user: { id: 1, username: 'demo', nickname: '演示' },
    authChecked: true,
  });
  api.getMemoOpenCount.mockResolvedValue(0);
});

afterEach(() => {
  cleanup();
  api.getMemoOpenCount.mockReset();
  api.signOut.mockReset();
});

describe('AppShell · 信息架构（阶段 B）', () => {
  it('侧栏把「新建行程」作为固定主动作，而不是混在导航分组里', () => {
    renderShell();

    const newTrip = screen.getByRole('button', { name: /新建行程/ });
    expect(newTrip.className).toContain('sb-new-trip');
    // 导航分组里不再有同名入口：主动作只有一处
    const nav = screen.getAllByRole('button').filter((b) => b.className.includes('sb-link'));
    expect(nav.some((b) => b.textContent?.includes('新建行程'))).toBe(false);
  });

  it('一级导航按用户任务组织：行程/助手/旅行资料，开发诊断不叫「Agent 运行观察」', () => {
    renderShell();

    expect(screen.getByRole('button', { name: '我的行程' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'AI 助手' })).toBeTruthy();
    // 攻略库已并入 AI 助手，不再占一级导航；知识库能力仍由对话内的追问/保存提供
    expect(screen.queryByRole('button', { name: '攻略库' })).toBeNull();
    expect(screen.getByRole('button', { name: '记账' })).toBeTruthy();
    expect(screen.getByRole('button', { name: '备忘' })).toBeTruthy();
    // 运行诊断不再单独出现在侧栏（路由仍在，供开发者直接访问）
    expect(screen.queryByRole('button', { name: /运行诊断/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Agent 运行观察/ })).toBeNull();
  });

  it('当前页导航带 aria-current=page', () => {
    const { container } = renderShell('travel');

    // 导航只有侧栏一处：当前页标记唯一，不重复
    const current = Array.from(container.querySelectorAll('[aria-current="page"]')).map((el) =>
      el.textContent?.replace(/\s/g, ''),
    );
    expect(current).toEqual(['我的行程']);

    const home = Array.from(container.querySelectorAll('.sb-link')).find((el) =>
      el.textContent?.includes('首页'),
    ) as HTMLElement;
    expect(home.getAttribute('aria-current')).toBeNull();
  });

  it('导航只由侧栏承载，不再渲染底部标签栏', () => {
    const { container } = renderShell();

    expect(container.querySelector('.app-tabbar')).toBeNull();
    const nav = container.querySelector('nav[aria-label="主导航"]');
    expect(nav?.className).toBe('sb-modules');
    const links = Array.from(container.querySelectorAll('.sb-link'));
    expect(links.length).toBeGreaterThan(0);
    links.forEach((el) => expect(el.tagName).toBe('BUTTON'));
  });

  it('登出按钮有可访问名称，点击清本地登录态并调用 signOut', () => {
    renderShell();

    fireEvent.click(screen.getByRole('button', { name: '退出登录' }));

    expect(api.signOut).toHaveBeenCalledTimes(1);
  });

  it('运行诊断不再注册到侧栏（active=diagnostics 也不产生入口）', () => {
    const { container } = renderShell('diagnostics');

    // 诊断页仍保留路由（/settings/diagnostics），但侧栏没有任何入口，也没有旧名称
    expect(container.querySelector('.sb-footer')?.textContent ?? '').not.toContain('诊断');
    expect(container.textContent).not.toContain('Agent 运行观察');
    expect(Array.from(container.querySelectorAll('[aria-current="page"]'))).toHaveLength(0);
  });
});
