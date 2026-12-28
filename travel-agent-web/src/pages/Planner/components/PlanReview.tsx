import { WarningOutlined } from '@ant-design/icons';
import type { RequirementRow } from '../planForm';
import { Button } from 'antd';
import type { RequirementConflict } from '../planningInput';

interface StepConfirmProps {
  onReviewGuide?: () => void;
  /** 结构化需求：第 3 步与右侧摘要共用同一份口径 */
  requirementRows: RequirementRow[];
  conflicts: RequirementConflict[];
  onResolve: (conflict: RequirementConflict, choice: 'form' | 'notes') => void;
  /** 待核实项：解析置信度不足的字段 + 方案会替用户做的假设 */
  pendingItems: string[];
  /** 第 1、2 步的硬门禁文案；有值时说明恢复出来的需求不完整 */
  blockingIssue: string | null;
}

/** 第 3 步明确选择冲突值后才能生成。 */
export function PlanStepConfirm({
  onReviewGuide,
  requirementRows,
  conflicts,
  onResolve,
  pendingItems,
  blockingIssue,
}: StepConfirmProps) {
  return (
    <div className="plan3-step-body">
      <div className="plan3-summary" data-testid="planner-summary">
        {conflicts.length > 0 && (
          <div className="plan3-pending" aria-live="polite">
            <b>请核对以下需求</b>
            {conflicts.map((c) => (
              <div
                key={c.field}
                className="plan3-conflict"
                role="group"
                aria-label={c.label + '冲突'}
              >
                <strong>{c.label}</strong>
                <div>
                  表单填的是「{c.current}」，特别要求写了「{c.fragment}」。
                </div>
                <div className="plan3-chips">
                  <Button size="small" onClick={() => onResolve(c, 'form')}>
                    以表单为准
                  </Button>
                  <Button size="small" onClick={() => onResolve(c, 'notes')}>
                    采用特别要求
                  </Button>
                </div>
              </div>
            ))}
          </div>
        )}
        <div className="plan3-summary-card">
          <dl className="plan3-rows">
            {requirementRows.map((row) => (
              <div className="plan3-sum-row" key={row.key}>
                <dt>{row.label}</dt>
                <dd>
                  {row.value || (
                    <span className={row.required ? 'plan3-missing' : 'plan3-empty'}>
                      {row.required ? '必填项还没填' : '未填写（可选）'}
                    </span>
                  )}
                </dd>
              </div>
            ))}
          </dl>
        </div>

        {onReviewGuide && <Button onClick={onReviewGuide}>返回核对候选</Button>}

        {pendingItems.length > 0 && (
          <div className="plan3-pending">
            <b>待核实字段</b>
            <ul>
              {pendingItems.map((item) => (
                <li key={item}>{item}</li>
              ))}
            </ul>
          </div>
        )}

        {blockingIssue && (
          <div className="plan3-hint" role="alert">
            <WarningOutlined aria-hidden="true" />
            <span>
              {blockingIssue}。{!conflicts.length && '请返回上一步修改后再生成计划。'}
            </span>
          </div>
        )}
      </div>
    </div>
  );
}

interface AsideProps {
  /** 只展示「已填内容 + 必填项」：把整张表都摆上去会变成第二份表单 */
  asideRows: RequirementRow[];
  /** 还没填的必填项标签，用于底部一行「还差：…」 */
  missingRequired: string[];
}

/**
 * 桌面端右侧常驻需求摘要：随表单实时更新，用户不用切到第 3 步就能核对。
 * 移动端不渲染（宽度不够，摘要会挤掉表单）。
 */
export function RequirementAside({ asideRows, missingRequired }: AsideProps) {
  return (
    <aside className="plan3-aside" aria-label="需求摘要">
      <div className="plan3-aside-head">
        <b>需求摘要</b>
        <span className="plan3-aside-badge">实时</span>
      </div>
      <dl className="plan3-aside-rows">
        {asideRows.map((row) => (
          <div className="plan3-aside-row" key={row.key}>
            <dt>{row.label}</dt>
            <dd>{row.value || '待填写'}</dd>
          </div>
        ))}
      </dl>
      <p className="plan3-aside-foot">
        {missingRequired.length === 0
          ? '基本信息已填，请在最后一步核对。'
          : `还差：${missingRequired.join('、')}`}
      </p>
    </aside>
  );
}
