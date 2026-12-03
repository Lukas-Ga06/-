import { createContext, lazy, Suspense, useContext, useEffect, useState } from 'react';
import { Badge, Button, Dropdown, Tooltip } from 'antd';
import type { MenuProps } from 'antd';
import {
  CheckSquareOutlined,
  CompassOutlined,
  DownOutlined,
  EnvironmentOutlined,
  HomeOutlined,
  LogoutOutlined,
  MoonOutlined,
  PlusOutlined,
  RobotOutlined,
  SettingOutlined,
  SunOutlined,
  WalletOutlined,
} from '@ant-design/icons';
import { useLocation, useNavigate } from 'react-router-dom';
import { useAuthStore } from '../store/authStore';
import { signOut } from '../api/auth';
import { useAccessTicket } from '../api/ticket';
import { useThemeStore } from '../store/themeStore';
import { useUIStore } from '../store/uiStore';
import { getMemoOpenCount } from '../api/memo';

/** 提醒铃单独成 chunk：首屏只需要一个占位，不把提醒轮询/通知逻辑塞进主包 */
const ReminderBell = lazy(() => import('./ReminderBell'));

/**
 * 信息架构（改造方案 §2）：一级导航只保留 4 个业务入口；
 * 新建旅行是固定主动作，备忘/知识库/诊断/设置/退出收进头像菜单。
 */
const NAV_ITEMS: { key: NavModule; label: string; path: string; icon: React.ReactNode }[] = [
  { key: 'home', label: '首页', path: '/', icon: <HomeOutlined /> },
  { key: 'travel', label: '旅行计划', path: '/travel', icon: <CompassOutlined /> },
  { key: 'expenses', label: '预算账单', path: '/expenses', icon: <WalletOutlined /> },
  { key: 'footprint', label: '旅行足迹', path: '/footprint', icon: <EnvironmentOutlined /> },
];

export type NavModule =
  | 'home'
  | 'planner'
  | 'schedule'
  | 'travel'
  | 'footprint'
  | 'expenses'
  | 'memos'
  | 'knowledge'
  | 'review'
  | 'assistant'
  | 'workbench'
  | 'diagnostics'
  | 'profile';

/** 嵌套在已有外壳内时不再重复渲染侧栏（例如旅行页用 Tabs 复用日程/足迹页） */
const InsideShell = createContext(false);

/** 智能旅行助手应用外壳：左侧固定侧栏（窄屏收成图标栏）+ 右侧内容区 */
export default function AppShell({
  active,
  children,
}: {
  active: NavModule;
  children: React.ReactNode;
}) {
  const insideShell = useContext(InsideShell);
  const navigate = useNavigate();
  const location = useLocation();
  const user = useAuthStore((s) => s.user);
  const themeMode = useThemeStore((s) => s.mode);
  const toggleTheme = useThemeStore((s) => s.toggle);
  const openAssistant = useUIStore((s) => s.openAssistant);
  // V41 已上传头像：<img> 不带 Authorization，读取要走 media-read 票据
  const ticket = useAccessTicket('media-read');

  // 备忘待办角标：AppShell 随页面切换重新挂载，每次导航拉一次最新计数（页内变化由备忘页顶栏实时展示）
  const [memoOpen, setMemoOpen] = useState(0);
  const userId = user?.id;
  useEffect(() => {
    if (!userId) return;
    let cancelled = false;
    getMemoOpenCount()
      .then((n) => {
        if (!cancelled) setMemoOpen(n);
      })
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
  }, [userId]);

  if (insideShell) {
    return <>{children}</>;
  }

  /** 头像菜单：不再占一级导航的次级入口 */
  const accountItems: MenuProps['items'] = [
    {
      key: 'memos',
      icon: <CheckSquareOutlined />,
      label: (
        <span className="sb-menu-label">
          备忘
          {memoOpen > 0 && <Badge count={memoOpen} size="small" overflowCount={99} />}
        </span>
      ),
      onClick: () => navigate('/memos'),
    },
    {
      key: 'profile',
      icon: <SettingOutlined />,
      label: '设置',
      onClick: () => navigate('/profile'),
    },
    { type: 'divider' },
    {
      key: 'diagnostics',
      icon: <SettingOutlined />,
      label: '运行诊断',
      onClick: () => navigate('/settings/diagnostics'),
    },
    {
      key: 'signout',
      icon: <LogoutOutlined />,
      label: '退出登录',
      danger: true,
      onClick: () => {
        signOut();
        navigate('/login');
      },
    },
  ];

  /** 全局 AI 入口：行程详情携带 tripId，其余页面按路由注入上下文 */
  const openAssistantHere = () => {
    const match = /^\/trip\/(\d+)/.exec(location.pathname);
    const tripId = match ? Number(match[1]) : null;
    openAssistant(tripId ? { tripId } : undefined);
  };

  // 头像 URL 拼接口径与 ProfilePage 一致：有头像时带上 media-read 票据
  const avatarSrc = user?.avatarUrl
    ? `${user.avatarUrl}${user.avatarUrl.includes('?') ? '&' : '?'}ticket=${encodeURIComponent(ticket ?? '')}`
    : null;

  return (
    <InsideShell.Provider value={true}>
      <div className="app-shell">
        <aside className="app-sidebar">
          <button
            type="button"
            className="sb-brand"
            data-testid="app-shell-brand"
            onClick={() => navigate('/')}
            aria-label="回到首页"
          >
            <span className="sb-logo" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none">
                <path d="M2 12h20" stroke="currentColor" strokeWidth="3" strokeLinecap="round" />
                <ellipse
                  cx="12"
                  cy="12"
                  rx="4.5"
                  ry="4.5"
                  fill="var(--accent)"
                  stroke="currentColor"
                  strokeWidth="2.5"
                />
              </svg>
            </span>
            <span className="sb-brand-text">AI 智能旅行助手</span>
          </button>

          {/* 固定主动作：新建旅行不再让用户在多个相似入口间选择 */}
          <Button
            type="primary"
            block
            icon={<PlusOutlined />}
            className="sb-new-trip"
            onClick={() => navigate('/planner')}
          >
            <span className="sb-new-trip-text">新建旅行</span>
          </Button>

          <nav className="sb-modules" aria-label="主导航">
            {NAV_ITEMS.map((m) => (
              <button
                key={m.key}
                type="button"
                className={`sb-link ${active === m.key ? 'active' : ''}`}
                onClick={() => navigate(m.path)}
                title={m.label}
                aria-current={active === m.key ? 'page' : undefined}
              >
                <span className="sb-icon" aria-hidden="true">
                  {m.icon}
                </span>
                <span className="sb-label">{m.label}</span>
              </button>
            ))}
          </nav>

          <div className="sb-footer">
            <Suspense fallback={<span className="sb-icon" aria-hidden="true" />}>
              <ReminderBell />
            </Suspense>
            <button
              type="button"
              className={`sb-link sb-theme ${themeMode === 'dark' ? 'is-dark' : ''}`}
              title={themeMode === 'dark' ? '切换到浅色模式' : '切换到暗色模式'}
              aria-label={themeMode === 'dark' ? '切换到浅色模式' : '切换到暗色模式'}
              data-testid="theme-toggle-sidebar"
              onClick={toggleTheme}
            >
              <span className="sb-icon" aria-hidden="true">
                {themeMode === 'dark' ? <SunOutlined /> : <MoonOutlined />}
              </span>
              <span className="sb-label">深色模式</span>
              <span
                className={`sb-switch ${themeMode === 'dark' ? 'on' : ''}`}
                aria-hidden="true"
              />
            </button>
            <Dropdown menu={{ items: accountItems }} trigger={['click']} placement="topRight">
              <button
                type="button"
                className={`sb-user ${active === 'profile' ? 'active' : ''}`}
                aria-label="账户菜单"
                aria-haspopup="menu"
              >
                <span className="sb-avatar">
                  {avatarSrc ? (
                    <img src={avatarSrc} alt="" />
                  ) : (
                    (user?.nickname || user?.username || '旅')[0]
                  )}
                </span>
                <span className="sb-user-name">{user?.nickname || user?.username}</span>
                <DownOutlined aria-hidden="true" className="sb-user-caret" />
              </button>
            </Dropdown>
          </div>
        </aside>
        <main className="app-content">{children}</main>
        {/* 全局 AI 入口：不占一级导航，所有业务页都可一键唤出右侧抽屉 */}
        <Tooltip title="AI 旅行助手" placement="left">
          <button
            type="button"
            className="assistant-fab"
            onClick={openAssistantHere}
            aria-label="打开 AI 助手"
            data-testid="assistant-fab"
          >
            <RobotOutlined aria-hidden="true" />
          </button>
        </Tooltip>
      </div>
    </InsideShell.Provider>
  );
}
