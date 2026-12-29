import { useState } from 'react';
import { Alert, Checkbox, Modal, Tag } from 'antd';
import {
  ArrowRightOutlined,
  CheckOutlined,
  CloseOutlined,
  DiffOutlined,
  DownOutlined,
  EditOutlined,
  PlusOutlined,
  StopOutlined,
  SwapOutlined,
  UpOutlined,
} from '@ant-design/icons';
import type { AgentResult, DiffChange } from '../../types/agent';
import { itineraryStatusLabel } from '../../types/trip';
import CitationList from '../CitationList';
import TransportCompareCard from '../TransportCompareCard';
import AlmanacCard from '../AlmanacCard';
import { transportSummaryText } from '../../lib/transport';

interface Props {
  open: boolean;
  result: AgentResult | null;
  /**
   * Batch 13：存在未解决 HIGH 问题时，用户必须先勾选「我已了解上述风险」，
   * 此时回调参数为 true（后端据此接受风险）；旧流程回调 false。
   */
  onConfirm: (acknowledgeIssues?: boolean) => void;
  onCancel: () => void;
  onRegenerate?: () => void;
  loading?: boolean;
}

/** SHA-256 内容指纹的短展示：前 8 + 后 8 位（64 位十六进制足够肉眼比对） */
function shortHash(hash: string): string {
  return hash.length > 16 ? `${hash.slice(0, 8)}…${hash.slice(-8)}` : hash;
}

const amount = new Intl.NumberFormat('zh-CN', {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});

function costText(value: number | null | undefined) {
  return value == null ? '未提供' : `¥${amount.format(value)}`;
}

function timeLabel(day?: number | null, start?: string | null) {
  const time = start?.match(/T(\d{2}:\d{2})/)?.[1];
  return [day == null ? null : `第 ${day} 天`, time].filter(Boolean).join(' · ');
}

function renderChange(c: DiffChange, key: number) {
  const isRemove = c.type === 'REMOVE';
  const isModify = c.type === 'MODIFY';
  return (
    <div key={key} className={`diff-row ${isRemove ? 'remove' : isModify ? 'modify' : 'add'}`}>
      <span className="dr-icon" aria-hidden="true">
        {isRemove ? <CloseOutlined /> : isModify ? <EditOutlined /> : <PlusOutlined />}
      </span>
      <div className="dr-content">
        <span className="dr-title">{c.title}</span>
        {c.detail && !isRemove && <span className="dr-detail">{c.detail}</span>}
      </div>
      <span className="dr-extra">
        <Tag>{isRemove ? '移除' : isModify ? '修改' : '新增'}</Tag>
        {timeLabel(c.dayIndex, c.startTime)}
        {c.cost != null && <span>{costText(c.cost)}</span>}
      </span>
    </div>
  );
}

/** Plan Diff：任何 AI 修改都不直接覆盖，先 Diff → 确认 → Commit */
export default function PlanDiff({
  open,
  result,
  onConfirm,
  onCancel,
  onRegenerate,
  loading,
}: Props) {
  const changes = result?.diff?.changes ?? [];
  const retained = result?.diff?.retainedItems;
  const pendingCosts = result?.budget?.pendingCosts ?? [];
  const before = result?.diff?.budgetBefore ?? result?.budget?.previousTotal;
  const after = result?.diff?.budgetAfter ?? result?.budget?.total;
  const delta =
    before == null || after == null ? null : Math.round(after * 100) - Math.round(before * 100);
  const invalidated = result?.failureCode === 'PLAN_INVALIDATED';
  const highRisk = result?.confirmation?.riskLevel === 'HIGH';
  const warnings = result?.warnings ?? [];
  const contentHash = result?.confirmation?.contentHash;
  const citations = result?.citations ?? [];
  // 交通对比（火车 vs 自驾）：本轮没有给出发地时后端不带该字段，缺失不等于查询失败
  const transport = result?.confirmation?.transport ?? null;
  // 出发日黄历：与 plan_update 是同一份数据；没有出发日期或计算失败时后端不带该字段
  const almanac = result?.confirmation?.almanac ?? null;

  // Batch 13：审核结论与「未解决高风险必须显式接受」的确认门槛
  const review = result?.review ?? null;
  const blocked = review?.blocked === true;
  const issues = review?.issues ?? [];
  const repairs = review?.repairs ?? [];
  const attempts = review?.attempts ?? 0;
  // requiresAcknowledgement 是 review.blocked 的派生字段；旧后端两者都没有 → false
  const ackRequired = result?.confirmation?.requiresAcknowledgement ?? blocked;
  const [ack, setAck] = useState(false);
  // 交通对比默认折叠：确认弹窗的主体是「这次要提交什么变更」，对比只作决策参考，
  // 不能把 diff 与预算挤出首屏；摘要行保证一眼能看到有没有对比、各是什么结论。
  const [transportOpen, setTransportOpen] = useState(false);
  // 每次弹窗打开/换成另一个方案都重新要求勾选：在渲染期收敛（值变化时调整 state），
  // 避免 effect 内同步 setState 多跑一轮渲染。
  const [ackSeed, setAckSeed] = useState({ open, planId: result?.planId });
  if (ackSeed.open !== open || ackSeed.planId !== result?.planId) {
    setAckSeed({ open, planId: result?.planId });
    setAck(false);
  }

  if (invalidated) {
    return (
      <Modal
        open={open}
        title="方案已失效"
        okText={onRegenerate ? '重新生成方案' : '返回重新发起'}
        cancelText="关闭"
        onOk={onRegenerate ?? onCancel}
        onCancel={onCancel}
      >
        <div data-testid="plan-diff-dialog">
          <Alert type="warning" showIcon message={result.message} />
          {!onRegenerate && <p>请返回对话，按当前行程重新发送调整需求。</p>}
        </div>
      </Modal>
    );
  }

  const handleOk = () => {
    if (ackRequired && !ack) return; // 按钮已 disabled，这里只做兜底
    onConfirm(ackRequired ? ack : false);
  };

  return (
    <Modal
      open={open}
      title={
        <span>
          <DiffOutlined aria-hidden="true" /> 方案确认 · 原方案 → 新方案
        </span>
      }
      okText="确认修改"
      cancelText="取消"
      onOk={handleOk}
      onCancel={onCancel}
      confirmLoading={loading}
      // 确认按钮的 data-testid 交给 antd Button：它会透传到真实 <button>，e2e 直接点
      // 未勾选「接受风险」时按钮 disabled：高风险必须显式确认，不能一键提交
      okButtonProps={{
        danger: highRisk,
        'data-testid': 'plan-diff-confirm',
        disabled: ackRequired && !ack,
      }}
      width={640}
      // 交通对比卡叠加后内容会超过一屏：只让弹窗主体滚动，确认按钮始终可见
      styles={{ body: { maxHeight: '70vh', overflowY: 'auto' } }}
    >
      {/* data-testid 必须放在有实际尺寸的内容容器上：antd 的 .ant-modal-root 只是零尺寸包裹层，
          零尺寸元素会被 Playwright 判为 hidden，把 testid 标在 Modal 上会让 e2e 永远不可见 */}
      <div data-testid="plan-diff-dialog">
        {blocked ? (
          <Alert
            type="error"
            showIcon
            message="存在未解决的问题，需明确接受风险后才能提交"
            description={result?.confirmation?.summary || undefined}
            style={{ marginBottom: 14, marginTop: 4 }}
          />
        ) : (
          result?.confirmation?.summary && (
            <Alert
              type={highRisk ? 'warning' : 'info'}
              showIcon
              message={result.confirmation.summary}
              description={
                highRisk ? '本次调整的预计费用超出适用预算，请确认后再提交。' : undefined
              }
              style={{ marginBottom: 14, marginTop: 4 }}
            />
          )
        )}
        <div className="plan-arrangements">
          {changes.length > 0 && (
            <section aria-label="本次调整">
              <h3>
                本次调整 <span>{changes.length} 项</span>
              </h3>
              {changes.map((change, index) => renderChange(change, index))}
            </section>
          )}
          {!!retained?.length && (
            <section aria-label="保留安排">
              <h3>
                保留安排 <span>{retained.length} 项</span>
              </h3>
              {retained.map((item) => (
                <div key={item.id} className="diff-row retained">
                  <span className="dr-icon" aria-hidden="true">
                    <CheckOutlined />
                  </span>
                  <span className="dr-title">{item.title}</span>
                  <span className="dr-extra">
                    <Tag>{itineraryStatusLabel(item.status)}</Tag>
                    {timeLabel(item.dayIndex, item.startTime)}
                  </span>
                </div>
              ))}
            </section>
          )}
        </div>
        {(before != null || after != null) && (
          <div className="diff-budget-box" aria-label="预计费用">
            <div>
              <div className="db-label">调整前预计费用</div>
              <div className="db-value">{costText(before)}</div>
            </div>
            <ArrowRightOutlined aria-hidden="true" />
            <div>
              <div className="db-label">{pendingCosts.length ? '已知小计' : '调整后预计费用'}</div>
              <div className="db-value">{costText(after)}</div>
            </div>
            {!pendingCosts.length && delta != null && (
              <div className="diff-budget-delta">
                {delta === 0
                  ? '费用不变'
                  : `${delta > 0 ? '增加' : '减少'} ${costText(Math.abs(delta) / 100)}`}
              </div>
            )}
          </div>
        )}
        {pendingCosts.length > 0 && (
          <Alert
            type="warning"
            showIcon
            message={'以下费用待核实，未计入小计：' + pendingCosts.join('、')}
          />
        )}
        {transport && (
          <div className="plan-transport" data-testid="plan-diff-transport">
            <button
              type="button"
              className="pt-toggle"
              data-testid="plan-diff-transport-toggle"
              aria-expanded={transportOpen}
              onClick={() => setTransportOpen((open) => !open)}
            >
              <SwapOutlined className="pt-icon" aria-hidden="true" />
              <span className="pt-label">交通对比</span>
              <span className="pt-summary">{transportSummaryText(transport)}</span>
              <span className="pt-action">
                {transportOpen ? '收起' : '展开'}
                {transportOpen ? <UpOutlined /> : <DownOutlined />}
              </span>
            </button>
            {transportOpen && (
              <div className="pt-body">
                <TransportCompareCard compare={transport} />
              </div>
            )}
          </div>
        )}
        {almanac && (
          <div className="plan-almanac" data-testid="plan-diff-almanac">
            <AlmanacCard almanac={almanac} />
          </div>
        )}
        {review && (
          <div className="plan-review" data-testid="plan-review">
            <div className="plan-review-head">
              <b>审核结论</b>
              <span
                className={`pr-badge ${blocked ? 'blocked' : review.passed ? 'passed' : 'warn'}`}
              >
                {blocked ? '存在未解决高风险' : review.passed ? '审核通过' : '审核未通过'}
              </span>
            </div>
            {issues.length > 0 && (
              <div className="plan-review-issues" data-testid="plan-review-issues">
                {issues.map((issue, i) => (
                  <div
                    key={`${issue.type}-${i}`}
                    className={`plan-warning-row ${issue.severity === 'HIGH' ? 'high' : 'medium'}`}
                  >
                    <span className="pw-icon">
                      {issue.severity === 'HIGH' ? <StopOutlined aria-hidden="true" /> : '⚠'}
                    </span>
                    <span className="pw-text">{issue.message}</span>
                  </div>
                ))}
              </div>
            )}
            {repairs.length > 0 && (
              <div className="plan-review-repairs" data-testid="plan-review-repairs">
                已自动重规划 {attempts} 次：{repairs.join('；')}
              </div>
            )}
          </div>
        )}
        {/* 有结构化审核结论时问题已在上面逐条展示；warnings 是旧契约的同一批文案，不再重复渲染 */}
        {warnings.length > 0 && !review && (
          <div className="plan-warnings" data-testid="plan-diff-warnings">
            {warnings.map((w, i) => (
              <div key={i} className="plan-warning-row">
                <span className="pw-icon">⚠</span>
                <span className="pw-text">{w}</span>
              </div>
            ))}
          </div>
        )}
        {/* 知识依据：只在后端给出 citations 时展示；空数组不渲染，不伪造来源 */}
        <CitationList citations={citations} />
        {contentHash && (
          <div
            className="plan-fingerprint"
            data-testid="plan-diff-fingerprint"
            title={`方案内容 SHA-256：${contentHash}`}
          >
            <span className="pf-label">内容指纹</span>
            <span className="pf-value">{shortHash(contentHash)}</span>
            <span className="pf-hint">确认将绑定此方案内容</span>
          </div>
        )}
        {ackRequired && (
          <div className="plan-ack">
            <Checkbox
              data-testid="plan-diff-ack"
              checked={ack}
              onChange={(e) => setAck(e.target.checked)}
            >
              我已了解上述风险，仍然提交
            </Checkbox>
          </div>
        )}
      </div>
    </Modal>
  );
}
