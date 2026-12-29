import { useEffect, useRef, useState } from 'react';
import { Button, Checkbox, Input, InputNumber } from 'antd';
import { previewGuides, reviseGuide } from '../../../api/travelGuides';
import { getErrorStatus } from '../../../api/client';
import GuideEvidenceReview from './GuideEvidenceReview';
import { natureLabels, units } from '../guideReview';
import './guideReview.css';
import type { GuidePreview, GuideSource } from '../../../api/travelGuides';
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
    postId: g.platform && g.platform !== 'OTHER' ? g.postId?.trim() || undefined : undefined,
    publishedOn: g.publishedOn || undefined,
    nature: g.nature,
    place: kind === 'PLACE' || kind === 'QUOTE' ? g.place : undefined,
    terms: kind === 'QUOTE' ? g.terms : undefined,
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
  const [authorized, setAuthorized] = useState(!!form.guidePreview);
  const busy = !!form.guideBusy;
  const [error, setError] = useState('');
  const flight = useRef<AbortController | null>(null);
  const retryId = useRef<string | null>(null);
  const preview = form.guidePreview;
  const sources = form.guides.map(sourceOf);
  const issue = reviewIssue(sources);
  const [pending, setPending] = useState<ApiSchema<'Edit'>>();
  const focusId = useRef<string>();
  useEffect(() => {
    if (!focusId.current || !preview) return;
    document.getElementById('guide-' + focusId.current)?.focus();
    focusId.current = undefined;
  }, [preview]);

  useEffect(() => () => flight.current?.abort(), []);
  function invalidate() {
    flight.current?.abort();
    flight.current = null;
    retryId.current = null;
    setPending(undefined);
    setError('');
    patch({ guideBusy: false });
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
    setPending(edit);
    patch({ guideBusy: true });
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
      if (!controller.signal.aborted) {
        const status = getErrorStatus(failure);
        if (edit && (status === 404 || status === 409)) {
          retryId.current = null;
          patch({ guidePreview: undefined, selectedGuideIds: undefined });
        }
        setError(failure instanceof Error ? failure.message : '无法生成预览，请重试');
      }
      return;
    } finally {
      if (flight.current === controller) {
        flight.current = null;
        setPending(undefined);
        patch({ guideBusy: false });
      }
    }
    if (
      controller.signal.aborted ||
      (edit &&
        preview &&
        (result.previewId !== preview.previewId ||
          (result.revision ?? 0) <= (preview.revision ?? 0)))
    )
      return;
    focusId.current = edit?.candidateId ?? result.candidates[0]?.candidateId;
    retryId.current = null;
    patch({
      guidePreview: result,
      selectedGuideIds: result.candidates.filter((c) => c.included).map((c) => c.candidateId),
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
                  placeholder={g.terms?.currency ?? '人民币'}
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
            <SourceDetails guide={g} label={label} update={(fields) => update(i, fields)} />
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
        我确认有权使用这些资料，同意发送至本服务解析。原文不保存，核对预览保留 2
        小时。生成行程时可用匿名编号、类型和时段辅助模型排程，模型输入随运行记录保存，不含原文、地点名称与报价。
      </Checkbox>
      <Button
        aria-label={preview ? '重新生成预览' : '生成私有预览'}
        aria-busy={busy && !pending}
        loading={busy && !pending}
        disabled={busy || !authorized || !!issue}
        onClick={() => void submit()}
      >
        {preview ? '重新生成预览' : '生成私有预览'}
      </Button>
      {(issue || error) && <span role="alert">{issue || error}</span>}
      {preview && (
        <GuideEvidenceReview
          pending={pending}
          form={form}
          preview={preview}
          submit={submit}
          busy={busy}
        />
      )}
    </div>
  );
}

interface DetailsProps {
  guide: GuideInput;
  label: string;
  update: (fields: Partial<GuideInput>) => void;
}

function SourceDetails({ guide: g, label, update }: DetailsProps) {
  const place = g.place ?? {};
  const terms = g.terms ?? {};
  const setPlace = (p: GuideInput['place']) => update({ place: { ...place, ...p } });
  const setTerms = (t: GuideInput['terms']) => update({ terms: { ...terms, ...t } });
  const text = (
    title: string,
    value: string | undefined,
    change: (v: string | undefined) => void,
    type = 'text',
  ) => (
    <label>
      {title}
      <input
        aria-label={label + ' ' + title}
        type={type}
        value={value ?? ''}
        onChange={(e) => change(e.target.value || undefined)}
      />
    </label>
  );
  return (
    <details className="guide-more">
      <summary>补充来源、分店或报价条件（可选）</summary>
      <div className="guide-fields">
        <label>
          资料性质
          <select
            value={g.nature ?? ''}
            onChange={(e) =>
              update({ nature: (e.target.value || undefined) as GuideSource['nature'] })
            }
          >
            <option value="">按资料类型标记</option>
            {options(natureLabels)}
          </select>
        </label>
        {text('发布日期', g.publishedOn, (v) => update({ publishedOn: v }), 'date')}
        {g.platform &&
          g.platform !== 'OTHER' &&
          text('平台原文编号', g.postId, (v) => update({ postId: v }))}
        {(g.kind === 'PLACE' || g.kind === 'QUOTE') && (
          <>
            {text('所在城市', place.city, (city) => setPlace({ city }))}
            {text('分店', place.branch, (branch) => setPlace({ branch }))}
            {text('地点地址', place.address, (address) => setPlace({ address }))}
            {text('地图供应商', place.provider, (provider) => setPlace({ provider }))}
            {text('地点编号', place.poiId, (poiId) => setPlace({ poiId }))}
            <label>
              坐标系
              <select
                value={place.system ?? 'UNKNOWN'}
                onChange={(e) => setPlace({ system: e.target.value as typeof place.system })}
              >
                <option value="UNKNOWN">未知</option>
                <option>GCJ02</option>
                <option>WGS84</option>
                <option>BD09</option>
              </select>
            </label>
            <label>
              纬度
              <InputNumber
                min={-90}
                max={90}
                value={place.lat ?? null}
                onChange={(lat) => setPlace({ lat: lat ?? undefined })}
              />
            </label>
            <label>
              经度
              <InputNumber
                min={-180}
                max={180}
                value={place.lng ?? null}
                onChange={(lng) => setPlace({ lng: lng ?? undefined })}
              />
            </label>
          </>
        )}
        {g.kind === 'QUOTE' && (
          <>
            {text('适用日期', terms.date, (date) => setTerms({ date }), 'date')}
            {text('有效期至', terms.validUntil, (validUntil) => setTerms({ validUntil }), 'date')}
            {text('适用人群', terms.audience, (audience) => setTerms({ audience }))}
            <label>
              数量
              <InputNumber
                min={1}
                max={9999}
                value={terms.quantity ?? null}
                onChange={(quantity) => setTerms({ quantity: quantity ?? undefined })}
              />
            </label>
            <label>
              币种
              <select
                value={terms.currency ?? 'CNY'}
                onChange={(e) => setTerms({ currency: e.target.value })}
              >
                {['CNY', 'USD', 'HKD', 'EUR', 'JPY'].map((code) => (
                  <option key={code}>{code}</option>
                ))}
              </select>
            </label>
            <label>
              税费
              <select
                value={String(terms.taxIncluded ?? '')}
                onChange={(e) =>
                  setTerms({
                    taxIncluded: e.target.value === '' ? undefined : e.target.value === 'true',
                  })
                }
              >
                <option value="">不确定</option>
                <option value="true">已含税</option>
                <option value="false">未含税</option>
              </select>
            </label>
            {text('房型', terms.roomType, (roomType) => setTerms({ roomType }))}
            {text('适用范围', terms.scope, (scope) => setTerms({ scope }))}
          </>
        )}
      </div>
    </details>
  );
}
