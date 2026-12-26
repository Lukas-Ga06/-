import { useEffect } from 'react';
import { Drawer } from 'antd';
import { RobotOutlined } from '@ant-design/icons';
import { useLocation } from 'react-router-dom';
import ChatPanel from '../ChatPanel';
import PlanDiff from '../PlanDiff';
import { useUIStore } from '../../store/uiStore';
import { useAgentStore } from '../../store/agentStore';
import './assistantDrawer.css';

/**
 * 全局 AI 抽屉：所有页面共用同一个对话状态（agentStore），
 * 只由 uiStore 记录开关与路由上下文，不新开第二套会话。
 */
export default function AssistantDrawer() {
  const open = useUIStore((s) => s.assistantOpen);
  const context = useUIStore((s) => s.assistantContext);
  const request = useUIStore((s) => s.assistantRequest);
  const closeAssistant = useUIStore((s) => s.closeAssistant);
  const consumeRequest = useUIStore((s) => s.consumeAssistantRequest);

  const send = useAgentStore((s) => s.send);
  const streaming = useAgentStore((s) => s.streaming);
  const pendingConfirm = useAgentStore((s) => s.pendingConfirm);
  const canRegenerate = useAgentStore((s) => s.pendingRequest != null);
  const regenerate = useAgentStore((s) => s.regenerate);
  const confirm = useAgentStore((s) => s.confirm);
  const cancel = useAgentStore((s) => s.cancel);
  const setScope = useAgentStore((s) => s.setScope);

  const { pathname } = useLocation();
  // 行程页与规划页自己有确认弹窗（并负责确认后的数据刷新），全局层不再叠一个
  const pageOwnsConfirm = pathname.startsWith('/trip/') || pathname.startsWith('/planner');

  // 抽屉跟随上下文切换会话作用域：行程上下文继续原来的行程对话，其余走全局助手作用域
  useEffect(() => {
    if (!open) return;
    setScope(context.tripId ? `trip:${context.tripId}` : 'assistant');
  }, [open, context.tripId, setScope]);

  // 首页输入框 / 旧 /assistant?q= / 城市抽屉追问：打开抽屉后统一在这里发送一次
  useEffect(() => {
    if (!open || !request || streaming) return;
    send({
      message: request.message,
      tripId: request.tripId ?? context.tripId ?? null,
      currentDay: request.currentDay,
      selectedElement: request.selectedElement ?? null,
    });
    consumeRequest(request.id);
  }, [open, request, streaming, send, consumeRequest, context.tripId]);

  const contextLabel = (() => {
    if (context.label) return context.label;
    if (context.city) return `足迹 · ${context.city}`;
    if (context.tripId) return `行程 #${context.tripId}`;
    return '全局助手';
  })();

  return (
    <>
      <Drawer
        open={open}
        onClose={closeAssistant}
        placement="right"
        width={480}
        className="assistant-drawer"
        title={
          <div className="assistant-drawer-title">
            <span className="adt-main">
              <RobotOutlined aria-hidden="true" /> AI 旅行助手
            </span>
            <span className="adt-context" data-testid="assistant-context">
              {contextLabel}
            </span>
          </div>
        }
      >
        <div className="assistant-drawer-body">
          <ChatPanel
            tripId={context.tripId ?? null}
            placeholder="直接说你想完成什么，例如：把明天的安排改到下午、记一笔午餐 45 元"
          />
        </div>
      </Drawer>

      {!pageOwnsConfirm && (
        <PlanDiff
          open={!!pendingConfirm}
          result={pendingConfirm}
          onRegenerate={canRegenerate ? regenerate : undefined}
          onConfirm={(acknowledgeIssues) => void confirm(acknowledgeIssues)}
          onCancel={() => cancel()}
          loading={streaming}
        />
      )}
    </>
  );
}
