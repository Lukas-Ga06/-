import { CalendarOutlined } from '@ant-design/icons';
import type { AlmanacInfo } from '../../types/almanac';
import { formatSolarDate } from '../../lib/almanac';
import './almanac-card.css';

interface Props {
  almanac: AlmanacInfo;
}

/** 宜/忌词条：原样逐条展示，不合并不排序不缩写；列表为空时明确写「无」，不渲染空白行 */
function EntryRow({
  label,
  entries,
  tone,
  testId,
}: {
  label: string;
  entries: string[];
  tone: 'yi' | 'ji';
  testId: string;
}) {
  return (
    <div className="ac-row" data-testid={testId}>
      <span className="ac-label">{label}</span>
      {entries.length > 0 ? (
        <span className="ac-tags">
          {entries.map((entry, index) => (
            <span key={`${entry}-${index}`} className={`ac-tag ac-tag--${tone}`}>
              {entry}
            </span>
          ))}
        </span>
      ) : (
        <span className="ac-empty">无</span>
      )}
    </div>
  );
}

/**
 * 黄历卡：只排版后端给出的黄历数据，不计算、不补全、不改写词条。
 *
 * 展示口径：
 * - `suitable` / `unsuitable` 是后端原始词条，不合并不排序、不缩写成吉/凶；
 * - `travelAdvice` 只是「宜/忌词条里是否出现出行」的结果，不暗示可以据此择日出行；
 * - `disclaimer` 原样展示，不改写、不省略。
 */
export default function AlmanacCard({ almanac }: Props) {
  const dateText = formatSolarDate(almanac.solarDate);
  return (
    <section
      className="almanac-card"
      data-testid="almanac-card"
      aria-label={`黄历参考：${dateText}`}
    >
      <header className="ac-head">
        <span className="ac-title">
          <CalendarOutlined className="ac-title-icon" aria-hidden="true" />
          黄历参考
        </span>
        <span className="ac-date">{dateText}</span>
        <span className="ac-lunar">农历 {almanac.lunarDate}</span>
      </header>

      {almanac.ganzhi && <p className="ac-ganzhi">{almanac.ganzhi}</p>}

      {almanac.travelAdvice && (
        <div className="ac-row ac-row--advice" data-testid="almanac-travel-advice">
          <span className="ac-label">出行项</span>
          <span className="ac-advice">{almanac.travelAdvice}</span>
          <span className="ac-hint">按宜/忌词条是否含「出行」判定</span>
        </div>
      )}

      <EntryRow label="宜" entries={almanac.suitable ?? []} tone="yi" testId="almanac-suitable" />
      <EntryRow
        label="忌"
        entries={almanac.unsuitable ?? []}
        tone="ji"
        testId="almanac-unsuitable"
      />

      <footer className="ac-foot">
        {almanac.source && <span className="ac-source">来源：{almanac.source}</span>}
        {almanac.disclaimer && <p className="ac-disclaimer">{almanac.disclaimer}</p>}
      </footer>
    </section>
  );
}
