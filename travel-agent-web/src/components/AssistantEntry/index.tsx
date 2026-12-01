import { useEffect, useRef } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useUIStore } from '../../store/uiStore';
import { useAgentStore } from '../../store/agentStore';
import { getPendingPlan } from '../../api/agent';
import RouteLoading from '../RouteLoading';

/**
 * 旧 /assistant 路由的兜底入口：不再渲染独立页面，而是打开全局抽屉并消费查询参数。
 * 推荐路径仍是各页面的 AI 入口；这里保证旧书签、旧链接不 404。
 *
 * 单独成文件并按路由懒加载：agentStore / api/agent 只服务这条旧链接，
 * 不能进首屏主包（首屏只保留登录态恢复与路由骨架）。
 */
export default function AssistantEntry() {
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
