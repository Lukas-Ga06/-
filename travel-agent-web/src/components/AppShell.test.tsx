// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import AppShell from './AppShell';
import type { NavModule } from './AppShell';
import { useAuthStore } from '../store/authStore';
import { useUIStore } from '../store/uiStore';

const api = vi.hoisted(() => ({ getMemoOpenCount: vi.fn(), signOut: vi.fn() }));

vi.mock('../api/memo', () => ({ getMemoOpenCount: api.getMemoOpenCount }));
vi.mock('../api/auth', () => ({ signOut: api.signOut }));
vi.mock('../api/ticket', () => ({ useAccessTicket: () => 'media-ticket' }));
vi.mock('./ReminderBell', () => ({ default: () => <button type="button">提醒</button> }));

function renderShell(active: NavModule = 'home', path = '/') {
  return render(
    <MemoryRouter initialEntries={[path]}>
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
  useUIStore.getState().reset();
  api.getMemoOpenCount.mockResolvedValue(0);
});

afterEach(() => {
  cleanup();
  api.getMemoOpenCount.mockReset();
  api.signOut.mockReset();
});

describe('AppShell · 信息架构（改造方案 §2）', () => {
  it('一级导航严格只有四个业务入口', () => {
    renderShell();

    const nav = screen.getByRole('navigation', { name: '主导航' });
    const labels = Array.from(nav.querySelectorAll('.sb-link')).map((el) =>
      el.textContent?.replace(/\s/g, ''),
    );
    expect(labels).toEqual(['首页', '旅行计划', '预算账单', '旅行足迹']);
  });

  it('新建旅行是固定主动作，不占一级导航', () => {
    renderShell();

    const newTrip = screen.getByRole('button', { name: /新建旅行/ });
    expect(newTrip.className).toContain('sb-new-trip');
    const nav = screen.getByRole('navigation', { name: '主导航' });
    expect(nav.textContent).not.toContain('新建旅行');
  });

  it('备忘/诊断/退出收进头像菜单，不再占一级导航', async () => {
    renderShell();

    const nav = screen.getByRole('navigation', { name: '主导航' });
    expect(nav.textContent).not.toContain('备忘');
    expect(nav.textContent).not.toContain('诊断');

    fireEvent.click(screen.getByRole('button', { name: '账户菜单' }));
    expect(await screen.findByText('备忘')).toBeTruthy();
    expect(screen.getByText('运行诊断')).toBeTruthy();
    expect(screen.getByText('退出登录')).toBeTruthy();
  });

  it('当前页导航带 aria-current=page', () => {
    const { container } = renderShell('travel', '/travel');

    const current = Array.from(container.querySelectorAll('[aria-current="page"]')).map((el) =>
      el.textContent?.replace(/\s/g, ''),
    );
    expect(current).toEqual(['旅行计划']);

    const home = Array.from(container.querySelectorAll('.sb-link')).find((el) =>
      el.textContent?.includes('首页'),
    ) as HTMLElement;
    expect(home.getAttribute('aria-current')).toBeNull();
  });

  it('全局 AI 入口不占一级导航，点击打开抽屉', () => {
    renderShell();

    fireEvent.click(screen.getByTestId('assistant-fab'));

    expect(useUIStore.getState().assistantOpen).toBe(true);
    expect(useUIStore.getState().assistantContext.tripId ?? null).toBeNull();
  });

  it('在行程详情点亮全局入口时注入 tripId', () => {
    renderShell('travel', '/trip/42');

    fireEvent.click(screen.getByTestId('assistant-fab'));

    expect(useUIStore.getState().assistantOpen).toBe(true);
    expect(useUIStore.getState().assistantContext.tripId).toBe(42);
  });

  it('登出菜单项清本地登录态并调用 signOut', async () => {
    renderShell();

    fireEvent.click(screen.getByRole('button', { name: '账户菜单' }));
    fireEvent.click(await screen.findByText('退出登录'));

    await waitFor(() => expect(api.signOut).toHaveBeenCalledTimes(1));
  });

  it('导航只由侧栏承载，不再渲染底部标签栏', () => {
    const { container } = renderShell();

    expect(container.querySelector('.app-tabbar')).toBeNull();
    const nav = container.querySelector('nav[aria-label="主导航"]');
    expect(nav?.className).toBe('sb-modules');
  });
});

describe('AppShell · 侧栏账户区（V41 已上传头像）', () => {
  it('有 avatarUrl 时渲染带 media-read 票据的头像图', () => {
    useAuthStore.setState({
      user: { id: 1, username: 'demo', nickname: '演示', avatarUrl: '/api/users/1/avatar/raw' },
      authChecked: true,
    });

    const { container } = renderShell();

    const img = container.querySelector('.sb-avatar img');
    expect(img).not.toBeNull();
    expect(img?.getAttribute('src')).toBe('/api/users/1/avatar/raw?ticket=media-ticket');
    // alt 必须为空：按钮本身有 aria-label="账户菜单"，非空 alt 会触发 axe 的 label-content-name-mismatch
    expect(img?.getAttribute('alt')).toBe('');
  });

  it('没有 avatarUrl 时回退昵称首字，不渲染 img', () => {
    const { container } = renderShell();

    const avatar = container.querySelector('.sb-avatar');
    expect(avatar?.querySelector('img')).toBeNull();
    expect(avatar?.textContent).toBe('演');
  });

  it('昵称为空串时名称回落用户名，不渲染空白', () => {
    useAuthStore.setState({
      user: { id: 1, username: 'demo', nickname: '' },
      authChecked: true,
    });

    const { container } = renderShell();

    expect(container.querySelector('.sb-user-name')?.textContent).toBe('demo');
    expect(container.querySelector('.sb-avatar')?.textContent).toBe('d');
  });
});
