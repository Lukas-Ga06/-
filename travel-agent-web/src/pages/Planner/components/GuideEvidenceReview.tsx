import { useState, useEffect } from 'react';
import { Button, Checkbox, Input, InputNumber } from 'antd';
import type { GuideCandidate, GuidePreview, GuideSource } from '../../../api/travelGuides';
import type { ApiSchema } from '../../../types/api-contract';
import type { PlanFormState } from '../planForm';
import { duration } from '../planningInput';
import {
  candidateIssue,
  candidateLabel,
  decisionSummary,
  natureLabels,
  units,
  referenceOnly,
} from '../guideReview';

const states = {
  PARSED: '资料已解析',
  LINK_ONLY: '只有链接，未读取网页',
  NEEDS_INPUT: '无法识别，请手填',
};
const platforms = { BLOG: '游记平台', MERCHANT: '商家', PERSONAL: '个人记录', OTHER: '其他' };

interface ReviewProps {
  pending?: ApiSchema<'Edit'>;
  form: PlanFormState;
  preview: GuidePreview;
  busy: boolean;
  submit: (edit: ApiSchema<'Edit'>) => Promise<void>;
}

function sourceNumber(p: GuidePreview, id: string) {
  return p.sources.findIndex((s) => s.sourceId === id) + 1;
}

export default function GuideEvidenceReview(props: ReviewProps) {
  const { preview: p } = props;
  const [now, setNow] = useState(Date.now);
  const expires = Date.parse(p.expiresAt);
  useEffect(() => {
    const timer = window.setTimeout(
      () => setNow(Date.now()),
      Math.max(0, expires - Date.now() + 5),
    );
    return () => window.clearTimeout(timer);
  }, [expires]);
  const expired = expires <= now;
  return (
    <section data-testid="guide-review" aria-label="核对资料" className="guide-review">
      <div className="guide-heading">
        <strong>核对资料 · 第 {p.revision} 版</strong>
        <span aria-live="polite">
          {p.candidates.filter((c) => c.included).length} / {p.candidates.length} 已纳入
        </span>
      </div>
      {expired ? (
        <p role="alert">资料已过期，请重新生成预览</p>
      ) : (
        <p>
          有效至 {new Date(p.expiresAt).toLocaleString('zh-CN')}
          。必去与固定预约优先保留，其余候选按时间和预算安排。
        </p>
      )}
      <div className="guide-sources">
        {p.sources.map((s, i) => (
          <p key={s.sourceId}>
            <b>资料 {i + 1}</b> · {platforms[s.platform]} {s.origin} · {states[s.status]}
            {s.nature && ' · ' + natureLabels[s.nature]}
            {s.groupId && s.groupId !== s.sourceId && (
              <strong> · 与资料 {sourceNumber(p, s.groupId)} 同源</strong>
            )}
            {s.similarTo && (
              <strong> · 疑似转载资料 {sourceNumber(p, s.similarTo)}，分开计数</strong>
            )}
            {s.publishedOn && ' · 发布于 ' + s.publishedOn}
            {s.capturedAt && ' · 录入于 ' + new Date(s.capturedAt).toLocaleTimeString('zh-CN')}
          </p>
        ))}
      </div>
      <p>报价和营业时间待核实。合并保留全部出处，拆分恢复原始候选，已设的必去与预约留在主候选。</p>
      {!p.candidates.length && <p role="alert">请补充可识别的地点，或改为从零规划。</p>}
      {p.candidates.map((item, i) => (
        <CandidateReview
          key={p.previewId + '-' + p.revision + '-' + item.candidateId}
          {...props}
          item={item}
          index={i}
          busy={expired || props.busy}
        />
      ))}
    </section>
  );
}

function CandidateReview({
  preview: p,
  form,
  item,
  index,
  pending,
  busy,
  submit,
}: ReviewProps & { item: GuideCandidate; index: number }) {
  const [target, setTarget] = useState('');
  const id = item.candidateId;
  const saving = pending?.candidateId === id ? pending : undefined;
  const issue = candidateIssue(item, form, duration(form));
  const send = (fields: Omit<ApiSchema<'Edit'>, 'candidateId'>) =>
    void submit({ candidateId: id, ...fields });
  const evidence = item.evidence ?? [];
  const targets = p.candidates.filter((c) => c.included && c.candidateId !== id);
  const label = candidateLabel(item);
  return (
    <article
      className="guide-candidate"
      data-testid="guide-candidate"
      aria-label={label}
      tabIndex={-1}
      id={'guide-' + id}
      data-guide-blocked={!!issue}
      data-included={item.included}
    >
      <div className="guide-heading">
        <Checkbox
          aria-label={'纳入' + label}
          checked={saving?.included ?? !!item.included}
          disabled={busy}
          onChange={(e) =>
            send(
              e.target.checked
                ? { included: true }
                : { included: false, required: false, clearSlot: true },
            )
          }
        >
          <b>
            {index + 1}. {label}
          </b>
        </Checkbox>
        <span>
          {evidence.length} 条证据 · {item.independentSources} 个独立来源
        </span>
      </div>
      {item.included ? (
        <>
          <p>
            {decisionSummary(item)}
            {item.edited && ' · 手动修订'}
            {item.quoteId &&
              ' · 已采用资料 ' +
                sourceNumber(p, evidence.find((e) => e.id === item.quoteId)?.sourceId ?? '')}
            {item.pricePending && ' · 已标记待核实'}
          </p>
          {issue && <div role="alert">{issue}</div>}
          {item.notices?.map((message) => (
            <small key={message}>{message}</small>
          ))}
          <div className="plan3-chips">
            <Checkbox
              checked={saving?.required ?? !!item.required}
              disabled={busy}
              onChange={(e) => send({ required: e.target.checked })}
            >
              必去
            </Checkbox>
            <Checkbox
              checked={saving?.confirmPlace ?? !!item.placeConfirmed}
              disabled={busy}
              onChange={(e) => send({ confirmPlace: e.target.checked })}
            >
              已确认具体地点或分店
            </Checkbox>
            {evidence.some((e) => e.amount != null) && (
              <Button
                size="small"
                disabled={busy || item.pricePending}
                onClick={() => send({ pricePending: true })}
              >
                价格待核实
              </Button>
            )}
          </div>
        </>
      ) : (
        <small>已排除，不进入规划</small>
      )}
      {evidence.map((e) => {
        const n = sourceNumber(p, e.sourceId);
        const place = e.place;
        const terms = e.terms;
        const reference = referenceOnly(terms);
        const line = e.line
          ? form.guides[n - 1]?.content.split(/\r\n|[\n\r\v\f\u0085\u2028\u2029]/)[e.line - 1]
          : undefined;
        const price =
          e.amount == null
            ? '无报价'
            : (terms?.currency && terms.currency !== 'CNY' ? terms.currency + ' ' : '¥') +
              e.amount +
              ' / ' +
              (e.unit ? units[e.unit] : '单位待核实');
        return (
          <div className="guide-fact" key={e.id}>
            <div className="guide-heading">
              <b>
                资料 {n} · {e.name} · {price}
              </b>
              {e.searchHint ? (
                <span>搜索摘要仅供查找原出处</span>
              ) : reference ? (
                <span>仅供参考，已过期或非人民币</span>
              ) : (
                item.included &&
                e.unit &&
                e.amount != null && (
                  <Button
                    size="small"
                    onClick={() => send({ quoteId: e.id })}
                    disabled={busy || item.quoteId === e.id}
                  >
                    采用资料 {n} 的报价
                  </Button>
                )
              )}
            </div>
            <span>
              {[
                place.city,
                place.branch,
                place.address,
                place.provider,
                place.poiId,
                place.lat != null && [place.system ?? '坐标系未知', place.lat, place.lng].join(' '),
                terms?.date && '适用日 ' + terms.date,
                terms?.validUntil && '有效至 ' + terms.validUntil,
                terms?.audience,
                terms?.quantity && '数量 ' + terms.quantity,
                terms?.taxIncluded != null && (terms.taxIncluded ? '含税' : '未税'),
                terms?.roomType,
                terms?.scope,
              ]
                .filter(Boolean)
                .join(' · ')}
            </span>
            {line ? (
              <details>
                <summary>
                  资料 {n} · 第 {e.line} 行 · 片段 {e.segment}
                </summary>
                <blockquote>{line}</blockquote>
              </details>
            ) : (
              <small>手填资料</small>
            )}
            {e.slot && (
              <small>
                来源提及第 {e.slot.day} 天 {e.slot.start}–{e.slot.end}，请确认后再设为固定时段。
              </small>
            )}
          </div>
        );
      })}
      {item.included && (
        <>
          <EditCandidate item={item} busy={busy} submit={submit} />
          <SlotEditor item={item} busy={busy} days={duration(form)} send={send} />
          <div className="plan3-chips">
            {targets.length > 0 && (
              <>
                <select
                  aria-label="合并目标"
                  value={target}
                  disabled={busy}
                  onChange={(e) => setTarget(e.target.value)}
                >
                  <option value="">选择同一地点</option>
                  {targets.map((c) => (
                    <option key={c.candidateId} value={c.candidateId}>
                      {p.candidates.indexOf(c) + 1}. {candidateLabel(c)}
                    </option>
                  ))}
                </select>
                <Button
                  size="small"
                  disabled={busy || !target}
                  onClick={() => send({ mergeWith: target })}
                >
                  合并候选
                </Button>
              </>
            )}
            {evidence.length > 1 && (
              <Button size="small" disabled={busy} onClick={() => send({ split: true })}>
                拆分为原始候选
              </Button>
            )}
          </div>
        </>
      )}
      {item.reviewedAt && (
        <small>最近核对于 {new Date(item.reviewedAt).toLocaleString('zh-CN')}</small>
      )}
    </article>
  );
}

function SlotEditor({
  item,
  busy,
  days,
  send,
}: {
  item: GuideCandidate;
  busy: boolean;
  days: number;
  send: (fields: Omit<ApiSchema<'Edit'>, 'candidateId'>) => void;
}) {
  const initial = item.slot ?? item.evidence?.find((e) => e.slot)?.slot;
  const [day, setDay] = useState<number | null>(initial?.day ?? 1);
  const [start, setStart] = useState(initial?.start ?? '');
  const [end, setEnd] = useState(initial?.end ?? '');
  return (
    <details>
      <summary>固定时段</summary>
      <div className="guide-fields">
        <label>
          第几天
          <InputNumber min={1} max={days} value={day} onChange={setDay} />
        </label>
        <label>
          开始时间
          <input type="time" value={start} onChange={(e) => setStart(e.target.value)} />
        </label>
        <label>
          结束时间
          <input type="time" value={end} onChange={(e) => setEnd(e.target.value)} />
        </label>
      </div>
      {start && end && start >= end && <span role="alert">结束时间应晚于开始时间</span>}
      <div className="plan3-chips">
        <Button
          disabled={
            busy || !day || !Number.isInteger(day) || day > days || !start || !end || start >= end
          }
          onClick={() => day && send({ slot: { day, start, end } })}
        >
          保存时段
        </Button>
        {item.slot && (
          <Button disabled={busy} onClick={() => send({ clearSlot: true })}>
            取消固定时段
          </Button>
        )}
      </div>
    </details>
  );
}

function EditCandidate({
  item,
  busy,
  submit,
}: {
  item: GuideCandidate;
  busy: boolean;
  submit: (edit: ApiSchema<'Edit'>) => Promise<void>;
}) {
  const [name, setName] = useState(item.name);
  const [category, setCategory] = useState(item.category);
  const [minutes, setMinutes] = useState<number | null>(item.durationMinutes ?? null);
  const sameDuration = minutes === (item.durationMinutes ?? null);
  const [amount, setAmount] = useState<number | null>(item.amount ?? null);
  const [unit, setUnit] = useState(item.unit);
  return (
    <details>
      <summary>修订地点与报价</summary>
      <div className="guide-fields">
        <label>
          安排类型
          <select
            value={category ?? 'ATTRACTION'}
            onChange={(event) => {
              const value = event.target.value;
              if (value === 'HOTEL' || value === 'ATTRACTION' || value === 'RESTAURANT')
                setCategory(value);
            }}
          >
            <option value="ATTRACTION">景点</option>
            <option value="RESTAURANT">餐饮</option>
            <option value="HOTEL">住宿</option>
          </select>
        </label>
        <label>
          停留分钟数
          <InputNumber
            min={5}
            max={720}
            value={minutes}
            onChange={setMinutes}
            disabled={!!item.slot}
            placeholder={
              item.slot
                ? '使用固定时段'
                : category === 'HOTEL'
                  ? '30'
                  : category === 'RESTAURANT'
                    ? '60'
                    : '90'
            }
          />
        </label>
      </div>
      <div>
        原始记录 · {item.originalName}{' '}
        {item.originalAmount != null &&
          (item.evidence?.[0]?.terms?.currency ?? 'CNY') + ' ' + item.originalAmount}{' '}
        {item.originalUnit && units[item.originalUnit]}
      </div>
      <Input
        aria-label="修订名称"
        value={name}
        maxLength={60}
        onChange={(e) => setName(e.target.value)}
      />
      <div className="plan3-chips">
        <InputNumber
          aria-label="修订报价"
          min={0}
          max={1000000}
          value={amount}
          onChange={setAmount}
        />
        <select
          aria-label="修订单位"
          value={unit ?? ''}
          onChange={(e) => setUnit(e.target.value as GuideSource['unit'])}
        >
          <option value="">计价单位</option>
          {Object.entries(units).map(([key, value]) => (
            <option value={key} key={key}>
              {value}
            </option>
          ))}
        </select>
        <Button
          loading={busy}
          disabled={
            busy ||
            (name.trim() === item.name &&
              amount === (item.amount ?? null) &&
              unit === item.unit &&
              category === item.category &&
              sameDuration) ||
            (!sameDuration &&
              (minutes == null || minutes < 5 || minutes > 720 || !Number.isInteger(minutes))) ||
            !name.trim() ||
            (amount != null && !unit) ||
            (amount == null && !!unit)
          }
          onClick={() =>
            void submit({
              candidateId: item.candidateId,
              category: category === item.category ? undefined : category,
              durationMinutes: sameDuration ? undefined : (minutes ?? undefined),
              name: name.trim() === item.name ? undefined : name.trim(),
              ...(amount !== (item.amount ?? null) || unit !== item.unit
                ? { amount: amount ?? undefined, unit }
                : {}),
            })
          }
        >
          保存修订
        </Button>
      </div>
    </details>
  );
}
