import {
  BrowserRouter,
  Navigate,
  Route,
  Routes,
  useLocation,
  useNavigate,
  useSearchParams,
} from 'react-router-dom';
import { lazy, Suspense, useEffect, useRef } from 'react';
import type { ReactNode } from 'react';
import { App as AntApp, Button, Result, Spin } from 'antd';
import { useAuthStore } from './store/authStore';
import { useUIStore } from './store/uiStore';
import { useAgentStore } from './store/agentStore';
import { getPendingPlan } from './api/agent';
import { meApi } from './api/auth';
import {
  buildRateLimitNotice,
  getErrorRetryAfter,
  getErrorStatus,
  isAuthExpired,
  shouldRetryMe,
} from './api/client';
import PageTransition from './components/PageTransition';
import { ToastContainer } from './components/Toast';
import ErrorBoundary from './components/ErrorBoundary';

/** 全局 AI 抽屉按需加载：聊天面板/确认弹窗不进入首屏主包，只在第一次打开时下载 */
const AssistantDrawer = lazy(() => import('./components/AssistantDrawer'));
/** 离线提示条按需加载：在线场景不需要它的轮询与样式 */
const OfflineBanner = lazy(() => import('./components/OfflineBanner'));

/** /auth/me 被限流/服务端临时故障时的退避间隔；401 不重试 */
const ME_RETRY_DELAYS_MS = [1000, 2000];

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

// 路由级懒加载：echarts / 地图库等仅在对应页面打开时才下载，
// 避免所有页面 + 图表库 + 两套地图引擎都塞进首屏 bundle。
const Login = lazy(() => import('./pages/Login/LoginPage'));
const Home = lazy(() => import('./pages/Home'));
const Planner = lazy(() => import('./pages/Planner'));
const Trip = lazy(() => import('./pages/Trip'));
const Profile = lazy(() => import('./pages/Profile/ProfilePage'));
const Expenses = lazy(() => import('./pages/Expenses'));
const Memos = lazy(() => import('./pages/Memos'));
const Footprint = lazy(() => import('./pages/Footprint'));
const FootprintRecordsPage = lazy(() => import('./pages/Footprint/RecordsPage'));
const WishlistPage = lazy(() => import('./pages/Wishlist/WishlistPage'));
const StatsPage = lazy(() => import('./pages/Stats/StatsPage'));
const Travel = lazy(() => import('./pages/Travel'));
const Knowledge = lazy(() => import('./pages/Knowledge/KnowledgePage'));
const TripReview = lazy(() => import('./pages/TripReview'));
const Workbench = lazy(() => import('./pages/Workbench'));

/**
 * 登录态恢复「暂时失败」时的兜底页：429 限流 / 5xx / 断网都不代表用户没登录，
 * 所以既不跳 /login 也不清登录态，只提示重试。
 */
function SessionRecoveryFailed({ reason }: { reason: string }) {
  return (
    <div className="route-loading" data-testid="session-recovery-failed">
      <Result
        status="warning"
        title={reason}
        subTitle="登录状态已保留，没有退出登录；确认网络或稍等片刻后重试即可。"
        extra={
          <Button type="primary" onClick={() => window.location.reload()}>
            重新加载
          </Button>
        }
      />
    </div>
  );
}

function Protected({ children }: { children: ReactNode }) {
  const user = useAuthStore((s) => s.user);
  const authChecked = useAuthStore((s) => s.authChecked);
  const sessionError = useAuthStore((s) => s.sessionError);
  // 启动恢复进行中：等 /auth/me 探活完成再判断，避免误判成未登录
  if (!authChecked) {
    return (
      <div className="route-loading">
        <Spin size="large" />
      </div>
    );
  }
  if (!user) {
    // 只有「确实没登录（401）」才跳登录页；429/5xx/网络错误保留登录态并提示重试
    if (sessionError) {
      return <SessionRecoveryFailed reason={sessionError} />;
    }
    return <Navigate to="/login" replace />;
  }
  return <>{children}</>;
}

function RouteLoading() {
  return (
    <div className="route-loading">
      <Spin size="large" />
    </div>
  );
}

/**
 * 旧 /assistant 路由的兜底入口：不再渲染独立页面，而是打开全局抽屉并消费查询参数。
 * 推荐路径仍是各页面的 AI 入口；这里保证旧书签、旧链接不 404。
 */
function AssistantEntry() {
  const [params] = useSearchParams();
  const navigate = useNavigate();
  const openAssistant = useUIStore((s) => s.openAssistant);
  const askAssistant = useUIStore((s) => s.askAssistant);
  const restorePending = useAgentStore((s) => s.restorePending);
  const started = useRef(false);

  useEffect(() => {
    // StrictMode 会重复执行一次 effect：只允许消费一次，避免同一条命令发两遍
    if (started.current) return;
    started.current = true;

    const q = params.get('q');
    const rawTripId = Number(params.get('tripId'));
    const tripId = Number.isFinite(rawTripId) && rawTripId > 0 ? rawTripId : null;
    const planId = params.get('planId');

    if (tripId) openAssistant({ tripId });
    if (q) {
      askAssistant({
        message: q,
        tripId,
        currentDay: useUIStore.getState().selectedDay,
        selectedElement: useUIStore.getState().selectedElement,
      });
    } else if (!planId) {
      openAssistant();
    }
    if (planId) {
      // 刷新/分享带 planId 的旧链接：找回待确认方案，由全局确认弹窗继续确认
      getPendingPlan(planId)
        .then((result) => restorePending(result))
        .catch(() => undefined);
    }
    navigate('/', { replace: true });
  }, [params, navigate, openAssistant, askAssistant, restorePending]);

  return <RouteLoading />;
}

/** 包裹路由切换的过渡动画 */
function AnimatedRoutes() {
  const location = useLocation();
  return (
    // key 按 pathname：切换页面时重置错误边界，上一页的渲染异常不会锁死下一页
    <ErrorBoundary key={location.pathname}>
      <Suspense fallback={<RouteLoading />}>
        <PageTransition variant="slide" duration={280}>
          <Routes location={location}>
            <Route path="/login" element={<Login />} />
            <Route
              path="/"
              element={
                <Protected>
                  <Home />
                </Protected>
              }
            />
            <Route
              path="/planner"
              element={
                <Protected>
                  <Planner />
                </Protected>
              }
            />
            <Route
              path="/trip/:id"
              element={
                <Protected>
                  <Trip />
                </Protected>
              }
            />
            <Route
              path="/trip/:id/review"
              element={
                <Protected>
                  <TripReview />
                </Protected>
              }
            />
            {/* 回顾列表页已删除：回顾能力保留在 /trip/:id/review，旧链接回旅行计划 */}
            <Route path="/review" element={<Navigate to="/travel" replace />} />
            <Route
              path="/expenses"
              element={
                <Protected>
                  <Expenses />
                </Protected>
              }
            />
            <Route
              path="/memos"
              element={
                <Protected>
                  <Memos />
                </Protected>
              }
            />
            {/* 已退役模块：旧链接回首页，不产生 404 */}
            <Route path="/office" element={<Navigate to="/" replace />} />
            <Route path="/learning" element={<Navigate to="/" replace />} />
            <Route path="/health" element={<Navigate to="/" replace />} />
            {/* 日程已并入行程详情，旧链接回旅行计划 */}
            <Route path="/schedule" element={<Navigate to="/travel" replace />} />
            {/* 全局 AI 助手：旧路由打开右侧抽屉后回首页，不再渲染独立页面 */}
            <Route
              path="/assistant"
              element={
                <Protected>
                  <AssistantEntry />
                </Protected>
              }
            />
            <Route
              path="/travel"
              element={
                <Protected>
                  <Travel />
                </Protected>
              }
            />
            <Route
              path="/footprint"
              element={
                <Protected>
                  <Footprint />
                </Protected>
              }
            />
            {/* 记录墙：筛选条件全在 URL 里，链接可直接分享（9.4 / 9.5） */}
            <Route
              path="/footprint/records"
              element={
                <Protected>
                  <FootprintRecordsPage />
                </Protected>
              }
            />
            {/* 心愿单：行前的「想去哪里」，成行后一键生成足迹（V40） */}
            <Route
              path="/footprint/wishlist"
              element={
                <Protected>
                  <WishlistPage />
                </Protected>
              }
            />
            {/* 足迹统计：指标卡 + 四张图，数据来自 GET /api/footprints/stats（M3） */}
            <Route
              path="/footprint/stats"
              element={
                <Protected>
                  <StatsPage />
                </Protected>
              }
            />
            <Route
              path="/knowledge"
              element={
                <Protected>
                  <Knowledge />
                </Protected>
              }
            />
            {/* 运行诊断已迁入「设置 > 诊断」（方案 §6.2）；旧链接继续可用 */}
            <Route path="/workbench" element={<Navigate to="/settings/diagnostics" replace />} />
            <Route
              path="/settings/diagnostics"
              element={
                <Protected>
                  <Workbench />
                </Protected>
              }
            />
            <Route
              path="/profile"
              element={
                <Protected>
                  <Profile />
                </Protected>
              }
            />
            <Route path="*" element={<Navigate to="/" replace />} />
          </Routes>
        </PageTransition>
      </Suspense>
    </ErrorBoundary>
  );
}

export default function App() {
  const setUser = useAuthStore((s) => s.setUser);
  const markAuthChecked = useAuthStore((s) => s.markAuthChecked);
  const { message } = AntApp.useApp();

  // 登录态恢复：token 不再持久化在 localStorage，刷新后凭 httpOnly Cookie 换回用户资料。
  // 按状态码区分语义（B8）：401 = 确实未登录 → 清登录态，交给 Protected 跳登录页；
  // 429/5xx/网络错误 = 登录态可能仍然有效 → 保留登录态 + 退避重试（1s、2s），
  // 重试仍失败则提示「稍后重试」，绝不把用户静默踢回登录页。
  useEffect(() => {
    let cancelled = false;

    const restore = async (): Promise<void> => {
      for (let attempt = 0; ; attempt += 1) {
        try {
          const resp = await meApi();
          if (cancelled) return;
          setUser({
            id: resp.id,
            username: resp.username,
            nickname: resp.nickname,
            bio: resp.bio ?? null,
            avatarUrl: resp.avatarUrl ?? null,
          });
          return;
        } catch (err) {
          if (cancelled) return;
          const status = getErrorStatus(err);
          if (isAuthExpired(status)) {
            // 401：Cookie 确实失效，清掉本地登录态（Protected 随后跳 /login）
            useAuthStore.getState().logout();
            return;
          }
          // 纯网络错误（断网 / 服务完全不可达）：PWA 的离线承诺是「已打开过的行程还能看」，
          // 此时必须用上次登录的公开资料先渲染界面，否则 /auth/me 一失败就整站停在恢复页，
          // 预缓存的 app shell 与运行时缓存的行程数据永远显示不出来。
          // 恢复在线后由 online 监听重新校验（401 才登出）。
          if (status === undefined) {
            const cached = useAuthStore.getState().restoreCachedUser();
            if (cached) {
              message.warning('网络不可用：已进入离线模式，仅显示本地缓存数据');
              return;
            }
          }
          const delay = ME_RETRY_DELAYS_MS[attempt];
          if (shouldRetryMe(status) && delay !== undefined) {
            await sleep(delay);
            if (cancelled) return;
            continue;
          }
          const notice =
            status === 429
              ? buildRateLimitNotice(getErrorRetryAfter(err))
              : '登录状态校验失败：网络或服务暂时不可用';
          useAuthStore.getState().setSessionError(notice);
          message.warning(notice);
          return;
        }
      }
    };

    restore().finally(() => {
      if (!cancelled) markAuthChecked();
    });

    return () => {
      cancelled = true;
    };
  }, [setUser, markAuthChecked, message]);

  // 恢复在线：重新校验登录态。401 才登出（登录确实过期），其它失败保持离线界面，
  // 避免弱网抖动把用户踢回登录页；成功后顺带刷新缓存里的用户资料。
  useEffect(() => {
    const revalidate = async (): Promise<void> => {
      if (!useAuthStore.getState().user) return;
      try {
        const resp = await meApi();
        setUser({
          id: resp.id,
          username: resp.username,
          nickname: resp.nickname,
          bio: resp.bio ?? null,
          avatarUrl: resp.avatarUrl ?? null,
        });
      } catch (err) {
        if (isAuthExpired(getErrorStatus(err))) {
          useAuthStore.getState().logout();
        }
      }
    };
    window.addEventListener('online', revalidate);
    return () => window.removeEventListener('online', revalidate);
  }, [setUser]);

  return (
    <BrowserRouter>
      {/* 离线提示条放在路由外层：登录页/规划页（不套 AppShell）也能看到 */}
      <Suspense fallback={null}>
        <OfflineBanner />
      </Suspense>
      <AnimatedRoutes />
      <Suspense fallback={null}>
        <AssistantDrawer />
      </Suspense>
      <ToastContainer />
    </BrowserRouter>
  );
}
