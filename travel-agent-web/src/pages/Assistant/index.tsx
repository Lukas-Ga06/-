import { useEffect, useRef } from 'react';
import { useSearchParams } from 'react-router-dom';
import { RobotOutlined } from '@ant-design/icons';
import AppShell from '../../components/AppShell';
import ChatPanel from '../../components/ChatPanel';
import PlanDiff from '../../components/PlanDiff';
import { getPendingPlan } from '../../api/agent';
import { useAgentStore } from '../../store/agentStore';
import { useAgentScope } from '../../hooks/useAgentScope';
import './assistant.css';

/** AI 助手：旅行场景统一对话入口（行程规划 / 记账 / 备忘 / 日程 / 旅行知识库） */
export default function Assistant() {
  useAgentScope('assistant');
  const [params, setParams] = useSearchParams();
  const send = useAgentStore((s) => s.send);
  const pendingConfirm = useAgentStore((s) => s.pendingConfirm);
  const confirm = useAgentStore((s) => s.confirm);
  const cancel = useAgentStore((s) => s.cancel);
  const streaming = useAgentStore((s) => s.streaming);
  const restorePending = useAgentStore((s) => s.restorePending);
  const startedRef = useRef(false);
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  // 离页即取消待发送的定时器：组件卸载后不能再发出请求（P0-01）
  useEffect(() => {
    return () => {
      if (timerRef.current !== null) {
        clearTimeout(timerRef.current);
        timerRef.current = null;
      }
    };
  }, []);

  // 会话隔离（阶段 C）：不再在离页时 reset 整个 store —— 助手面板有自己的作用域，
  // 行程页各自的作用域互不影响；回到助手仍能看到刚才的对话（§8.6）。

  // 刷新后凭 URL 上的 planId 找回待确认方案（此前刷新即丢，只能重新发起）
  useEffect(() => {
    const planId = params.get('planId');
    if (!planId || useAgentStore.getState().pendingConfirm) return;
    let alive = true;
    getPendingPlan(planId)
      .then((result) => {
        if (alive) restorePending(result);
      })
      .catch(() => {
        // 方案已过期/不属于当前用户：静默忽略（后端返回 404）
      });
    return () => {
      alive = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [params]);

  // 有待确认方案时把 planId 写进 URL，方便刷新与分享定位
  useEffect(() => {
    const planId = pendingConfirm?.planId;
    setParams(
      (prev) => {
        const next = new URLSearchParams(prev);
        if (planId) {
          next.set('planId', planId);
        } else {
          next.delete('planId');
        }
        return next;
      },
      { replace: true },
    );
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pendingConfirm?.planId]);

  // 从总览输入框跳转而来时自动发送一次。
  // 关键：先把 q 从 URL 上消费掉，再发送 —— 否则刷新 / 前进后退会再执行一次，
  // 「记一下明天办签证」这类写入类命令就会重复落库（P0-01）。
  // 放在最后一个参数相关 effect：URL 写入以本 effect 为准，不会被 planId 同步覆盖。
  useEffect(() => {
    const q = params.get('q');
    if (!q || startedRef.current) return;
    startedRef.current = true;
    const rawTripId = Number(params.get('tripId'));
    const tripId = Number.isFinite(rawTripId) && rawTripId > 0 ? rawTripId : null;
    setParams(
      (prev) => {
        const next = new URLSearchParams(prev);
        next.delete('q');
        next.delete('tripId');
        return next;
      },
      { replace: true },
    );
    timerRef.current = setTimeout(() => {
      timerRef.current = null;
      send({ message: q, tripId });
    }, 120);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [params]);

  // acknowledgeIssues：存在未解决高风险时由确认弹窗的勾选门槛传入
  const onConfirm = async (acknowledgeIssues?: boolean) => {
    await confirm(acknowledgeIssues);
  };

  return (
    <AppShell active="assistant">
      <div className="dash-wrap assistant-page">
        <div className="dash-greeting">
          <div>
            <h1>
              <RobotOutlined aria-hidden="true" className="page-title-icon" /> AI 助手
            </h1>
            <div className="dg-date">
              旅行场景统一对话入口：行程规划 · 日程管理 · 记账 · 备忘 · 攻略
              （直接说「把明天的签证改到下午 4 点」「把这段存成攻略：…」）
            </div>
          </div>
        </div>
        <div className="dash-card fade-up assistant-panel">
          <ChatPanel placeholder="告诉我你想完成什么……（如：记一下明天办签证）" />
        </div>
        <PlanDiff
          open={!!pendingConfirm}
          result={pendingConfirm}
          onConfirm={onConfirm}
          onCancel={() => cancel()}
          loading={streaming}
        />
      </div>
    </AppShell>
  );
}
