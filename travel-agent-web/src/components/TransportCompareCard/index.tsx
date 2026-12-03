import { ArrowRightOutlined } from '@ant-design/icons';
import ExternalProviderStatus from '../ExternalProviderStatus';
import {
  dataSourceLabel,
  formatDuration,
  formatMoney,
  formatTravelDate,
  providersOf,
} from '../../lib/transport';
import type { TransportCompareResult, TransportOption } from '../../types/transport';
import './transport-card.css';

interface Props {
  compare: TransportCompareResult;
}

function stationText(option: TransportOption): string {
  return [option.fromStation, option.toStation].filter(Boolean).join(' → ');
}

function clockText(option: TransportOption): string {
  return [option.departTime, option.arriveTime].filter(Boolean).join(' - ');
}

/** 费用：拿不到金额时明确写「未知」，不显示 ¥0 假装免费 */
function costText(option: TransportOption, unknownText: string): string {
  if (!option.available) return '不可用';
  return option.estimatedCost != null ? `¥${formatMoney(option.estimatedCost)}` : unknownText;
}

/** 火车与航班共用一行结构：编号 + 站/机场 + 时刻 + 时长 + 费用口径 */
function ServiceOptionRow({
  option,
  testId,
  unknownCostText,
}: {
  option: TransportOption;
  testId: string;
  unknownCostText: string;
}) {
  const stations = stationText(option);
  const clock = clockText(option);
  const duration = formatDuration(option.durationMinutes);
  return (
    <li className="tc-option" data-testid={testId} data-option-name={option.name}>
      <span className="tc-option-main">
        <span className="tc-option-name">{option.name}</span>
        {stations && <span className="tc-option-stations">{stations}</span>}
      </span>
      <span className="tc-option-time">
        {clock && <span className="tc-option-clock">{clock}</span>}
        {duration && <span className="tc-option-duration">{duration}</span>}
      </span>
      <span className="tc-option-cost">{costText(option, unknownCostText)}</span>
      {option.costDescription && <span className="tc-option-desc">{option.costDescription}</span>}
      {!option.available && option.unavailableReason && (
        <span className="tc-option-desc tc-option-desc--warn">{option.unavailableReason}</span>
      )}
    </li>
  );
}

function TrainOptionRow({ option }: { option: TransportOption }) {
  return (
    <ServiceOptionRow option={option} testId="transport-train-option" unknownCostText="票价未知" />
  );
}

/** 航班只有动态没有票价：拿不到金额时写「无票价」，不显示 ¥0 假装免费 */
function FlightOptionRow({ option }: { option: TransportOption }) {
  return (
    <ServiceOptionRow option={option} testId="transport-flight-option" unknownCostText="无票价" />
  );
}

function DrivingOptionRow({ option }: { option: TransportOption }) {
  const duration = formatDuration(option.durationMinutes);
  return (
    <li
      className="tc-option tc-option--driving"
      data-testid="transport-driving-option"
      data-option-name={option.name}
    >
      <span className="tc-option-main">
        <span className="tc-option-name">{option.name}</span>
        {duration && <span className="tc-option-duration">{duration}</span>}
      </span>
      <span className="tc-option-cost">{costText(option, '费用未知')}</span>
      {option.costDescription && <span className="tc-option-desc">{option.costDescription}</span>}
      {!option.available && option.unavailableReason && (
        <span className="tc-option-desc tc-option-desc--warn">{option.unavailableReason}</span>
      )}
    </li>
  );
}

/**
 * 火车 / 航班 / 自驾对比卡：只排版后端给出的数据，不计算、不补全、不排序。
 *
 * 展示口径（方案 §5.2）：
 * - 费用必须与口径说明一起出现（席别、人数、油费参数、是否含过路费）；航班没有票价，
 *   显示「无票价」而不是 ¥0；
 * - 车次/航班结果只是本次查询的代表性班次，不描述成全量比较；
 * - 对比仅作决策参考：不锁定席位、不购票、不可预订，确认方案不会自动下单。
 */
export default function TransportCompareCard({ compare }: Props) {
  const trainOptions = compare.options.filter((option) => option.type === 'train');
  const flightOptions = compare.options.filter((option) => option.type === 'flight');
  const drivingOptions = compare.options.filter((option) => option.type === 'driving');
  const providers = providersOf(compare);
  const meta = [
    formatTravelDate(compare.travelDate),
    compare.passengers != null ? `${compare.passengers} 人` : '',
  ].filter(Boolean);
  const trainSource = dataSourceLabel(trainOptions[0]?.dataSource ?? 'mcp-train12306');
  const flightSource = dataSourceLabel(flightOptions[0]?.dataSource ?? 'mcp-variflight');
  const drivingSource = dataSourceLabel(drivingOptions[0]?.dataSource ?? 'amap');

  return (
    <section
      className="transport-card"
      data-testid="transport-compare-card"
      aria-label={`交通对比：${compare.departure} 到 ${compare.destination}`}
    >
      <header className="tc-head">
        <span className="tc-title">交通对比</span>
        <span className="tc-route">
          {compare.departure}
          <ArrowRightOutlined className="tc-route-arrow" aria-hidden="true" />
          {compare.destination}
        </span>
        {meta.length > 0 && <span className="tc-meta">{meta.join(' · ')}</span>}
      </header>

      <section className="tc-group" data-testid="transport-group-train" aria-label="火车">
        <div className="tc-group-head">
          <h4 className="tc-group-name">火车</h4>
          <span className="tc-source">来源：{trainSource}</span>
        </div>
        {trainOptions.length > 0 ? (
          <ul className="tc-options">
            {trainOptions.map((option, index) => (
              <TrainOptionRow
                key={`${option.name}-${option.departTime ?? index}`}
                option={option}
              />
            ))}
          </ul>
        ) : (
          <p className="tc-empty" data-testid="transport-train-empty">
            本次没有可用车次。
          </p>
        )}
      </section>

      {compare.flight != null && (
        <section className="tc-group" data-testid="transport-group-flight" aria-label="航班">
          <div className="tc-group-head">
            <h4 className="tc-group-name">航班</h4>
            <span className="tc-source">来源：{flightSource}</span>
          </div>
          {flightOptions.length > 0 ? (
            <ul className="tc-options">
              {flightOptions.map((option, index) => (
                <FlightOptionRow
                  key={`${option.name}-${option.departTime ?? index}`}
                  option={option}
                />
              ))}
            </ul>
          ) : (
            <p className="tc-empty" data-testid="transport-flight-empty">
              本次没有可用航班。
            </p>
          )}
        </section>
      )}

      <section className="tc-group" data-testid="transport-group-driving" aria-label="自驾">
        <div className="tc-group-head">
          <h4 className="tc-group-name">自驾</h4>
          <span className="tc-source">来源：{drivingSource}</span>
        </div>
        {drivingOptions.length > 0 ? (
          <ul className="tc-options">
            {drivingOptions.map((option, index) => (
              <DrivingOptionRow key={`${option.name}-${index}`} option={option} />
            ))}
          </ul>
        ) : (
          <p className="tc-empty" data-testid="transport-driving-empty">
            本次没有可用驾车路线。
          </p>
        )}
      </section>

      <p className="tc-note">
        车次为本次查询的代表性班次，非全量比较；票价与余票来自第三方 12306 托管镜像，可能滞后，以
        12306 实际信息为准。航班为实时动态查询，不含票价、不可预订，仅供参考；两城直线距离不足 800
        km 且火车有结果时不查询航班。自驾费用为估算，参数与过路费口径见费用说明，非实时结算。
        对比只作决策参考：确认方案不会购票、锁定席位或预订航班。
      </p>

      <ExternalProviderStatus providers={providers} queriedAt={compare.queriedAt} />
    </section>
  );
}
