import { useEffect, useRef, useState } from 'react';
import { Button, Checkbox, Input, InputNumber } from 'antd';
import { previewGuides, reviseGuide } from '../../../api/travelGuides';
import type { GuideCandidate, GuidePreview, GuideSource } from '../../../api/travelGuides';
import type { ApiSchema } from '../../../types/api-contract';
import { newRequestId } from '../../../store/agentStore';
import { GUIDE_MAX_CHARS, GUIDES_MAX_TOTAL } from '../planningInput';
import type { GuideInput, PlanFormState } from '../planForm';
import type { PatchPlanForm } from './types';

const kinds = { TEXT: '文字攻略', PLACE: '手填地点', QUOTE: '商家报价', LINK: '来源链接' } as const;
const platforms = {
  BLOG: '游记平台',
  MERCHANT: '商家',
  PERSONAL: '个人记录',
  OTHER: '其他',
} as const;
const units = { PERSON: '每人', ROOM_NIGHT: '每间每晚', TOTAL: '整单' } as const;
const states = {
  PARSED: '已提取候选',
  LINK_ONLY: '只有链接，未读取网页',
  NEEDS_INPUT: '未识别地点，请手填',
} as const;

function options<T extends string>(values: Record<T, string>) {
  return Object.keys(values).map((key) => (
    <option key={key} value={key}>
      {values[key as T]}
    </option>
  ));
}

function sourceOf(g: GuideInput, index: number): GuideSource {
  const kind = g.kind ?? 'TEXT';
  return {
    kind,
    sourceId: 's' + (index + 1),
    platform: g.platform ?? 'OTHER',
    authorized: true,
    content: kind === 'TEXT' ? g.content : undefined,
    name: kind === 'QUOTE' || kind === 'PLACE' ? g.name?.trim() : undefined,
    amount: kind === 'QUOTE' ? g.amount : undefined,
    unit: kind === 'QUOTE' ? g.unit : undefined,
    url: g.url?.trim() || undefined,
  };
}

function site(value: string) {
  let url: URL;
  try {
    url = new URL(value);
  } catch {
    return undefined;
  }
  return /^https?:$/.test(url.protocol) && !url.username && !url.password ? url.origin : undefined;
}

function forPreview(source: GuideSource): GuideSource {
  return {
    ...source,
    url: source.url && site(source.url),
    content: source.content?.replace(/(?:https?:\/\/|www\.)\S+/gi, 'www._'),
  };
}

function reviewIssue(sources: GuideSource[]) {
  let total = 0;
  for (const [i, source] of sources.entries()) {
    const label = '资料 ' + (i + 1) + ' ';
    if (source.kind === 'TEXT') {
      if (!source.content?.trim()) return label + '请填写攻略正文';
      if (source.content.length > GUIDE_MAX_CHARS)
        return label + '超出 ' + (source.content.length - GUIDE_MAX_CHARS) + ' 字';
      total += source.content.length;
    }
    if (source.url && !site(source.url)) return label + '请使用不含登录信息的 HTTP 或 HTTPS 链接';
    if (source.kind === 'LINK' && !source.url) return label + '请填写来源链接';
    if ((source.kind === 'PLACE' || source.kind === 'QUOTE') && !source.name)
      return label + '请填写地点名称';
    if (source.kind === 'QUOTE' && (source.amount == null || !source.unit))
      return label + '请填写报价和单位';
  }
  if (total > GUIDES_MAX_TOTAL) return '资料合计超出 ' + (total - GUIDES_MAX_TOTAL) + ' 字';
  return null;
}

interface Props {
  form: PlanFormState;
  patch: PatchPlanForm;
}

export default function GuideSourceEditor({ form, patch }: Props) {
  const [authorized, setAuthorized] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const flight = useRef<AbortController | null>(null);
  const retryId = useRef<string | null>(null);
  const preview = form.guidePreview;
  const sources = form.guides.map(sourceOf);
  const issue = reviewIssue(sources);
  const selected = form.selectedGuideIds ?? [];

  useEffect(() => () => flight.current?.abort(), []);
  function invalidate() {
    flight.current?.abort();
    flight.current = null;
    retryId.current = null;
    setError('');
    setBusy(false);
  }
  function change(guides: GuideInput[]) {
    invalidate();
    patch({ guides });
  }
  function update(i: number, fields: Partial<GuideInput>) {
    change(form.guides.map((g, j) => (i === j ? { ...g, ...fields } : g)));
  }
  async function submit(edit?: ApiSchema<'Edit'>) {
    if (flight.current || (!edit && (!authorized || issue))) return;
    if (!edit && preview) patch({ guidePreview: undefined, selectedGuideIds: undefined });
    const controller = new AbortController();
    flight.current = controller;
    setBusy(true);
    setError('');
    retryId.current ??= newRequestId();
    let result: GuidePreview;
    try {
      result =
        edit && preview
          ? await reviseGuide(preview, [edit], controller.signal)
          : await previewGuides(
              {
                previewRequestId: retryId.current,
                destination: form.destination.trim(),
                sources: sources.map(forPreview),
              },
              controller.signal,
            );
    } catch (failure) {
      if (!controller.signal.aborted)
        setError(failure instanceof Error ? failure.message : '无法生成预览，请重试');
      return;
    } finally {
      if (flight.current === controller) {
        flight.current = null;
        setBusy(false);
      }
    }
    if (controller.signal.aborted) return;
    retryId.current = null;
    patch({
      guidePreview: result,
      selectedGuideIds: result.candidates
        .filter((c) => c.included && (!edit || selected.includes(c.candidateId)))
        .map((c) => c.candidateId),
    });
  }

  return (
    <div className="guide-editor">
      <p>
        最多 3 份，每篇 6,000 字，合计 15,000
        字。请先移除订单号、电话等个人信息。链接仅标明站点，不会访问网页。
      </p>
      {form.guides.map((g, i) => {
        const label = '资料 ' + (i + 1);
        const kind = g.kind ?? 'TEXT';
        return (
          <div className="plan3-guide" key={i}>
            <div className="plan3-guide-head">
              <b>{label}</b>
              {form.guides.length > 1 && (
                <Button type="text" onClick={() => change(form.guides.filter((_, j) => j !== i))}>
                  移除
                </Button>
              )}
            </div>
            <div className="plan3-chips">
              <select
                aria-label={label + ' 类型'}
                value={kind}
                onChange={(e) => update(i, { kind: e.target.value as GuideSource['kind'] })}
              >
                {options(kinds)}
              </select>
              <select
                aria-label={label + ' 来源'}
                value={g.platform ?? 'OTHER'}
                onChange={(e) => update(i, { platform: e.target.value as GuideSource['platform'] })}
              >
                {options(platforms)}
              </select>
            </div>
            {kind === 'TEXT' && (
              <Input.TextArea
                aria-label={label + ' 正文'}
                placeholder="粘贴攻略正文……"
                rows={4}
                value={g.content}
                onChange={(e) => update(i, { content: e.target.value })}
                showCount
              />
            )}
            {kind === 'TEXT' && (
              <small>
                建议每行一个地点，例如「地点：西湖，门票0元/人」。也会匹配目的地目录中的名称。
              </small>
            )}
            {(kind === 'QUOTE' || kind === 'PLACE') && (
              <Input
                aria-label={label + ' 地点名称'}
                placeholder="地点名称，含分店"
                maxLength={60}
                value={g.name ?? ''}
                onChange={(e) => update(i, { name: e.target.value })}
              />
            )}
            {kind === 'QUOTE' && (
              <div className="plan3-chips">
                <InputNumber
                  aria-label={label + ' 报价'}
                  placeholder="人民币"
                  min={0}
                  max={1000000}
                  value={g.amount ?? null}
                  onChange={(value) => update(i, { amount: value ?? undefined })}
                />
                <select
                  aria-label={label + ' 单位'}
                  value={g.unit ?? ''}
                  onChange={(e) => update(i, { unit: e.target.value as GuideSource['unit'] })}
                >
                  <option value="">计价单位</option>
                  {options(units)}
                </select>
              </div>
            )}
            <Input
              aria-label={label + ' 来源链接'}
              placeholder={kind === 'LINK' ? '来源链接' : '来源链接（可选）'}
              value={g.url ?? ''}
              onChange={(e) => update(i, { url: e.target.value })}
            />
          </div>
        );
      })}
      <Button
        disabled={form.guides.length >= 3}
        onClick={() => change([...form.guides, { title: '', content: '' }])}
      >
        再添加一篇攻略
      </Button>
      <Checkbox
        checked={authorized}
        onChange={(e) => {
          invalidate();
          setAuthorized(e.target.checked);
          if (!e.target.checked) patch({ guidePreview: undefined, selectedGuideIds: undefined });
        }}
      >
        我确认有权使用这些资料，同意发送至本服务解析。原文不保存，核对结果保留 2 小时。
      </Checkbox>
      <Button loading={busy} disabled={!authorized || !!issue} onClick={() => void submit()}>
        {preview ? '重新生成预览' : '生成私有预览'}
      </Button>
      {(issue || error) && <span role="alert">{issue || error}</span>}
      {preview && (
        <section data-testid="guide-review" aria-label="核对资料">
          <b>核对资料 · 第 {preview.revision} 版</b>
          <p>
            有效至 {new Date(preview.expiresAt).toLocaleString('zh-CN')}
            。下列候选暂不参与排程和计价。
          </p>
          {preview.sources.map((s, i) => (
            <p key={s.sourceId}>
              资料 {i + 1} · {platforms[s.platform]} {s.origin} · {states[s.status]}
            </p>
          ))}
          {preview.candidates.map((item) => {
            const index = preview.sources.findIndex((s) => s.sourceId === item.sourceId);
            const evidence = item.line
              ? form.guides[index]?.content.split(/\r\n?|\n/)[item.line - 1]
              : undefined;
            return (
              <div className="guide-candidate" key={item.candidateId}>
                <Checkbox
                  aria-label={'纳入' + item.name}
                  checked={selected.includes(item.candidateId)}
                  disabled={busy || !item.included}
                  onChange={(e) =>
                    patch({
                      selectedGuideIds: e.target.checked
                        ? [...selected, item.candidateId]
                        : selected.filter((id) => id !== item.candidateId),
                    })
                  }
                >
                  {item.name}
                </Checkbox>
                <span>
                  {item.amount == null
                    ? '价格待核实'
                    : '¥' + item.amount + ' · ' + (item.unit ? units[item.unit] : '单位待核实')}
                  {item.edited ? ' · 手动修订' : ''}
                </span>
                {evidence ? (
                  <details>
                    <summary>
                      资料 {index + 1} · 第 {item.line} 行
                    </summary>
                    {evidence}
                  </details>
                ) : (
                  <small>资料 {index + 1} · 手填</small>
                )}
                <EditCandidate
                  key={preview.previewId + '-' + preview.revision}
                  item={item}
                  busy={busy}
                  submit={submit}
                />
              </div>
            );
          })}
        </section>
      )}
    </div>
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
  const [amount, setAmount] = useState<number | null>(item.amount ?? null);
  const [unit, setUnit] = useState(item.unit);
  return (
    <details>
      <summary>修订地点与报价</summary>
      <div>
        原始记录 · {item.originalName} {item.originalAmount != null && '¥' + item.originalAmount}{' '}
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
          {options(units)}
        </select>
        <Button
          loading={busy}
          disabled={!name.trim() || (amount != null && !unit) || (amount == null && !!unit)}
          onClick={() =>
            void submit({ candidateId: item.candidateId, name, amount: amount ?? undefined, unit })
          }
        >
          保存修订
        </Button>
      </div>
    </details>
  );
}
