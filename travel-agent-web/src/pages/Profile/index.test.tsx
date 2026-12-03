// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { App } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import Profile from './ProfilePage';
import { useAuthStore } from '../../store/authStore';
import { useTripStore } from '../../store/tripStore';
import { ApiError } from '../../api/client';

const api = vi.hoisted(() => ({
  systemStatus: vi.fn(),
  deleteAccountApi: vi.fn(),
  exportAccountDataApi: vi.fn(),
  signOut: vi.fn(),
  updateProfileApi: vi.fn(),
  uploadAvatarApi: vi.fn(),
  deleteAvatarApi: vi.fn(),
}));

vi.mock('../../api/assistant', () => ({ systemStatus: api.systemStatus }));
vi.mock('../../api/auth', () => ({
  deleteAccountApi: api.deleteAccountApi,
  exportAccountDataApi: api.exportAccountDataApi,
  signOut: api.signOut,
  updateProfileApi: api.updateProfileApi,
  uploadAvatarApi: api.uploadAvatarApi,
  deleteAvatarApi: api.deleteAvatarApi,
}));

vi.mock('../../api/ticket', () => ({
  useAccessTicket: () => 'media-ticket',
  clearAccessTicketCache: vi.fn(),
}));

vi.mock('../../components/AppShell', () => ({
  default: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
}));

const navigateMock = vi.hoisted(() => vi.fn());
vi.mock('react-router-dom', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react-router-dom')>();
  return { ...actual, useNavigate: () => navigateMock };
});

const USER = { id: 1, username: 'demo', nickname: '演示用户' };

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/profile']}>
      <App>
        <Profile />
      </App>
    </MemoryRouter>,
  );
}

/** 打开注销弹窗、填密码并勾选确认 */
function fillDeleteForm(password = 'secret-123') {
  fireEvent.click(screen.getByTestId('open-delete-account'));
  fireEvent.change(screen.getByLabelText('当前密码'), { target: { value: password } });
  fireEvent.click(screen.getByRole('checkbox'));
}

beforeEach(() => {
  useAuthStore.setState({
    token: 'token-1',
    user: USER,
    authChecked: true,
    sessionError: null,
  });
  useTripStore.setState({
    trips: [],
    tripsLoading: false,
    tripsError: null,
    loadTrips: vi.fn().mockResolvedValue([]),
  });
  Object.values(api).forEach((fn) => fn.mockReset());
  navigateMock.mockReset();
  // happy-dom 没有 Blob URL 实现：导出流程只关心是否触发下载与释放
  Object.defineProperty(globalThis.URL, 'createObjectURL', {
    value: vi.fn(() => 'blob:mock'),
    writable: true,
    configurable: true,
  });
  Object.defineProperty(globalThis.URL, 'revokeObjectURL', {
    value: vi.fn(),
    writable: true,
    configurable: true,
  });
  api.systemStatus.mockResolvedValue({
    llmConfigured: true,
    llmModel: 'deepseek-chat',
    llmHint: '已配置',
    amapConfigured: false,
    geoHint: '未配置',
    timezone: 'Asia/Shanghai',
  });
});

afterEach(() => {
  cleanup();
});

describe('Profile · V41 资料与头像', () => {
  it('保存资料：提交昵称/简介并回填 store', async () => {
    api.updateProfileApi.mockResolvedValue({
      id: 1,
      username: 'demo',
      nickname: '新昵称',
      bio: '新简介',
      avatarUrl: null,
    });
    renderPage();

    fireEvent.change(screen.getByPlaceholderText('显示名称'), {
      target: { value: '新昵称' },
    });
    fireEvent.change(screen.getByPlaceholderText('一句话介绍自己'), {
      target: { value: '新简介' },
    });
    fireEvent.click(screen.getByTestId('profile-save'));

    await waitFor(() =>
      expect(api.updateProfileApi).toHaveBeenCalledWith({ nickname: '新昵称', bio: '新简介' }),
    );
    await waitFor(() => expect(useAuthStore.getState().user?.nickname).toBe('新昵称'));
    expect(useAuthStore.getState().user?.bio).toBe('新简介');
  });

  it('删除头像：调用接口并把 store 里的 avatarUrl 清空', async () => {
    useAuthStore.setState({
      token: 'token-1',
      user: { ...USER, avatarUrl: '/api/users/1/avatar/raw' },
      authChecked: true,
      sessionError: null,
    });
    api.deleteAvatarApi.mockResolvedValue({
      id: 1,
      username: 'demo',
      nickname: '演示用户',
      bio: null,
      avatarUrl: null,
    });
    renderPage();

    fireEvent.click(await screen.findByTestId('avatar-remove'));

    await waitFor(() => expect(api.deleteAvatarApi).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(useAuthStore.getState().user?.avatarUrl).toBeNull());
  });
});

describe('Profile · 导出数据（数据可携带）', () => {
  it('点击导出拉取本人数据并触发文件下载，登录态不变', async () => {
    api.exportAccountDataApi.mockResolvedValue({ formatVersion: '1', counts: { trips: 1 } });
    renderPage();

    fireEvent.click(screen.getByTestId('export-account-data'));

    await waitFor(() => expect(api.exportAccountDataApi).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(globalThis.URL.createObjectURL).toHaveBeenCalledTimes(1));
    expect(globalThis.URL.revokeObjectURL).toHaveBeenCalledWith('blob:mock');
    // 导出是只读动作：不清登录态、不跳转
    expect(useAuthStore.getState().user).toEqual(USER);
    expect(navigateMock).not.toHaveBeenCalled();
  });

  it('限流 429 只提示稍后再试，不清登录态也不跳转', async () => {
    api.exportAccountDataApi.mockRejectedValue(new ApiError('操作过于频繁，请 30 秒后再试', 429));
    renderPage();

    fireEvent.click(screen.getByTestId('export-account-data'));

    await waitFor(() => expect(api.exportAccountDataApi).toHaveBeenCalledTimes(1));
    expect(useAuthStore.getState().user).toEqual(USER);
    expect(useAuthStore.getState().token).toBe('token-1');
    expect(navigateMock).not.toHaveBeenCalled();
  });

  it('导出进行中按钮进入 loading，避免重复点击放大服务端压力', async () => {
    let resolveExport: (value: unknown) => void = () => undefined;
    api.exportAccountDataApi.mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveExport = resolve;
        }),
    );
    renderPage();

    fireEvent.click(screen.getByTestId('export-account-data'));

    const button = screen.getByTestId('export-account-data');
    await waitFor(() => expect(button.className).toContain('ant-btn-loading'));

    resolveExport({ formatVersion: '1', counts: {} });
    await waitFor(() => expect(button.className).not.toContain('ant-btn-loading'));
  });
});

describe('Profile · 注销账号（P0-D）', () => {
  it('危险区说明不可恢复，取消弹窗不发起请求、保持登录态', async () => {
    renderPage();

    expect(screen.getByText(/永久删除你的账号、全部行程、照片、会话/)).toBeTruthy();
    fireEvent.click(screen.getByTestId('open-delete-account'));

    expect(await screen.findByText(/当前账号/)).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));

    // happy-dom 下 Ant Modal 的关闭动画不会触发 motion end，只断言业务副作用：
    // 取消不应发起注销请求，也不应改变登录态。
    await waitFor(() => expect(api.deleteAccountApi).not.toHaveBeenCalled());
    expect(useAuthStore.getState().user).toEqual(USER);
  });

  it('密码为空时确认按钮不可提交，不发起请求', async () => {
    renderPage();

    fireEvent.click(screen.getByTestId('open-delete-account'));
    fireEvent.click(screen.getByRole('checkbox'));

    const confirm = screen.getByTestId('confirm-delete-account') as HTMLButtonElement;
    expect(confirm.disabled).toBe(true);
    fireEvent.click(confirm);

    expect(api.deleteAccountApi).not.toHaveBeenCalled();
  });

  it('密码错误（401）时内联提示并保持登录态，不跳登录页', async () => {
    api.deleteAccountApi.mockRejectedValue(new ApiError('密码错误', 401));
    renderPage();

    fillDeleteForm('wrong-password');
    fireEvent.click(screen.getByTestId('confirm-delete-account'));

    expect(await screen.findByTestId('delete-account-error')).toBeTruthy();
    expect(screen.getByTestId('delete-account-error').textContent).toContain('密码错误');
    expect(api.deleteAccountApi).toHaveBeenCalledWith('wrong-password');
    expect(useAuthStore.getState().user).toEqual(USER);
    expect(navigateMock).not.toHaveBeenCalled();
  });

  it('其他错误给出可重试文案，弹窗仍保留', async () => {
    api.deleteAccountApi.mockRejectedValue(new ApiError('数据库暂时不可用', 503));
    renderPage();

    fillDeleteForm();
    fireEvent.click(screen.getByTestId('confirm-delete-account'));

    expect(await screen.findByTestId('delete-account-error')).toBeTruthy();
    expect(screen.getByTestId('delete-account-error').textContent).toContain('数据库暂时不可用');
    expect(screen.queryByRole('dialog')).toBeTruthy();
    expect(useAuthStore.getState().user).toEqual(USER);
  });

  it('成功后清本地登录态并跳转 /login', async () => {
    api.deleteAccountApi.mockResolvedValue(undefined);
    renderPage();

    fillDeleteForm('secret-123');
    fireEvent.click(screen.getByTestId('confirm-delete-account'));

    await waitFor(() => expect(api.deleteAccountApi).toHaveBeenCalledWith('secret-123'));
    await waitFor(() => expect(navigateMock).toHaveBeenCalledWith('/login', { replace: true }));
    expect(useAuthStore.getState().user).toBeNull();
    expect(useAuthStore.getState().token).toBeNull();
    expect(api.signOut).not.toHaveBeenCalled();
  });
});

describe('Profile · 运行能力卡（最近一次真实验证时间）', () => {
  it('显示 LLM / 高德 / 天气 / 每个 MCP server 的最近成功与失败时间', async () => {
    api.systemStatus.mockResolvedValue({
      llmConfigured: true,
      llmVerified: false,
      llmModel: 'deepseek-chat',
      llmHint: '已配置',
      amapConfigured: true,
      geoHint: '高德已配置',
      timezone: 'Asia/Shanghai',
      llmLastVerifiedAt: '2026-11-27T21:55:02+08:00',
      llmLastFailureAt: '2026-11-27T22:05:02+08:00',
      amapLastVerifiedAt: null,
      amapLastFailureAt: '2026-11-27T20:00:00+08:00',
      weatherLastVerifiedAt: '2026-11-27T21:00:00+08:00',
      weatherLastFailureAt: null,
      mcpServers: [{ name: 'amap', lastVerifiedAt: '2026-11-27T21:10:00+08:00' }],
    });
    renderPage();

    const block = await screen.findByTestId('runtime-verification-times');
    expect(block.textContent).toContain('最近一次真实验证');
    expect(screen.getByTestId('verification-llm').textContent).toBe(
      '大模型：最近成功 2026-11-27 21:55:02 (+08:00) · 最近失败 2026-11-27 22:05:02 (+08:00)',
    );
    // 只有失败记录时不许编一个成功时间出来
    expect(screen.getByTestId('verification-route').textContent).toBe(
      '高德路线：最近失败 2026-11-27 20:00:00 (+08:00)',
    );
    expect(screen.getByTestId('verification-weather').textContent).toBe(
      '天气：最近成功 2026-11-27 21:00:00 (+08:00)',
    );
    expect(screen.getByTestId('verification-mcp:amap').textContent).toBe(
      'MCP · amap：最近成功 2026-11-27 21:10:00 (+08:00)',
    );
  });

  it('后端明确说从未发生（null）：显示「尚无真实验证记录」，页面上不出现任何时间', async () => {
    api.systemStatus.mockResolvedValue({
      llmConfigured: true,
      llmHint: '已配置',
      amapConfigured: false,
      geoHint: '未配置',
      timezone: 'Asia/Shanghai',
      llmLastVerifiedAt: null,
      llmLastFailureAt: null,
      amapLastVerifiedAt: null,
      amapLastFailureAt: null,
      weatherLastVerifiedAt: null,
      weatherLastFailureAt: null,
    });
    renderPage();

    const block = await screen.findByTestId('runtime-verification-times');
    expect(block.textContent).toContain('大模型：尚无真实验证记录');
    expect(block.textContent).toContain('高德路线：尚无真实验证记录');
    // 没发生过的验证不能被渲染成某个具体时间
    expect(block.textContent).not.toMatch(/\d{4}-\d{2}-\d{2}/);
  });

  it('旧后端不上报时间戳：整块不渲染，不把「未上报」显示成「从未验证」', async () => {
    renderPage();

    // 默认桩只有旧字段；等运行能力卡渲染完成后确认没有时间块
    await screen.findByText('运行能力');
    await waitFor(() => expect(api.systemStatus).toHaveBeenCalled());
    expect(screen.queryByTestId('runtime-verification-times')).toBeNull();
  });

  it('显示配置了日配额的 MCP server「今日 x / y」，用完时提示次日恢复', async () => {
    api.systemStatus.mockResolvedValue({
      llmConfigured: false,
      llmHint: '未配置',
      amapConfigured: false,
      geoHint: '未配置',
      timezone: 'Asia/Shanghai',
      mcpServers: [
        { name: 'variflight', callsToday: 12, maxCallsPerDay: 40 },
        { name: 'search', callsToday: 40, maxCallsPerDay: 40 },
        { name: 'amap', callsToday: null, maxCallsPerDay: null },
      ],
    });
    renderPage();

    const block = await screen.findByTestId('mcp-daily-quota');
    expect(block.textContent).toContain('MCP 今日配额');
    expect(screen.getByTestId('mcp-quota-mcp:variflight').textContent).toContain('今日 12 / 40');
    expect(screen.getByTestId('mcp-quota-mcp:variflight').textContent).toContain('剩余 28 次');
    // 当日用完：明确说次日恢复，而不是画成 0/0 或继续显示「剩余 0 次」
    expect(screen.getByTestId('mcp-quota-mcp:search').textContent).toContain('今日额度已用完');
    // 未配置日配额（null）的 server 不产出这一行
    expect(screen.queryByTestId('mcp-quota-mcp:amap')).toBeNull();
  });
});
