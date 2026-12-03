import { formatClock, providerLabel, providerStateView } from '../../lib/transport';
import type { ProviderStatus } from '../../types/transport';
import './provider-status.css';

interface Props {
  providers: ProviderStatus[];
  /** 本次对比的查询时间；缺失时不显示时效，绝不拿当前时间顶替 */
  queriedAt?: string | null;
}

/**
 * 外部数据源状态：严格按后端上报的 provider 字段渲染，前端不判断服务是否可用。
 *
 * 三条口径（与方案 §3.7 一致）：
 * - `not_called` 不等于 `available`：没调用过就不能说「已查询真实数据」；
 * - `no_results` 不是失败：查过了但这条路线没有符合条件的选项；
 * - 未知状态既不当地拿成功也不当失败，直接标「状态未知」。
 */
export default function ExternalProviderStatus({ providers, queriedAt }: Props) {
  if (providers.length === 0) {
    return null;
  }
  const queried = formatClock(queriedAt);
  return (
    <section className="provider-status" data-testid="provider-status" aria-label="外部数据源状态">
      <div className="ps-head">
        <span className="ps-title">数据来源状态</span>
        {queried && <span className="ps-time">查询于 {queried}</span>}
      </div>
      <ul className="ps-rows">
        {providers.map((provider) => {
          const view = providerStateView(provider.status);
          return (
            <li
              key={provider.provider}
              className="ps-row"
              data-provider={provider.provider}
              data-status={provider.status}
            >
              <span className="ps-name">{providerLabel(provider.provider)}</span>
              <span className={`ps-badge ps-badge--${view.tone}`}>{view.label}</span>
              <span className="ps-hint">{provider.hint || view.hint}</span>
            </li>
          );
        })}
      </ul>
      <p className="ps-note">状态由后端上报：未调用不等于可用，无结果也不是失败。</p>
    </section>
  );
}
