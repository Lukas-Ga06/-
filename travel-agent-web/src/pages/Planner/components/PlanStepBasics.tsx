import { hasQueryLink, effectiveCompanion } from '../planningInput';
import { useEffect, useRef, useState } from 'react';
import { AutoComplete, Button, DatePicker, Input, InputNumber, Radio, Tag } from 'antd';
import { WarningOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { searchCities, type CitySuggestion } from '../../../api/city';
import type { CompanionType, PlanFormState } from '../planForm';
import {
  spanDays,
  describeParsed,
  lowConfidenceHints,
  type ParsedPlanPrompt,
} from '../parsePrompt';
import type { PatchPlanForm } from './types';

/** 目的地补全防抖：太短会每敲一个字都请求一次，太长会让补全看起来没反应 */
const CITY_SEARCH_DEBOUNCE_MS = 300;
/** 与后端一致的最短查询长度：更短时后端返回空数组，这里也就不用发请求 */
const CITY_SEARCH_MIN_LENGTH = 2;

const COMPANION_CHIPS: { key: CompanionType; label: string }[] = [
  { key: 'alone', label: '独自' },
  { key: 'partner', label: '伴侣' },
  { key: 'friends', label: '朋友' },
  { key: 'parents', label: '带父母' },
  { key: 'kids', label: '带儿童' },
  { key: 'other', label: '其他' },
];

interface Props {
  form: PlanFormState;
  patch: PatchPlanForm;
  /** 一句话需求解析出的结构化结果；没有或没识别出字段时为 null */
  parsedPrompt: ParsedPlanPrompt | null;
  /** 「清除并手动填写」：清掉识别结果，回到空白表单（由页面执行） */
  onClearParsed: () => void;
}

/**
 * 第 1 步：基本信息（唯一必填步骤）。
 * 顶部是「一句话需求」的已识别字段摘要，正文只问目的地、出行时间、同行人员。
 */
export default function PlanStepBasics({ form, patch, parsedPrompt, onClearParsed }: Props) {
  const timeMode = form.startDate && form.endDate ? 'dates' : 'days';
  const parsedParts = parsedPrompt ? describeParsed(parsedPrompt) : [];
  const parsedHints = parsedPrompt ? lowConfidenceHints(parsedPrompt) : [];

  const [cityOptions, setCityOptions] = useState<CitySuggestion[]>([]);
  const [citySearching, setCitySearching] = useState(false);
  // 查询序号：迟到的响应据此丢弃，避免把上一次查询的候选盖到当前输入上
  const citySearchSeq = useRef(0);
  const citySearchTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(
    () => () => {
      if (citySearchTimer.current) clearTimeout(citySearchTimer.current);
    },
    [],
  );

  const searchCity = (keyword: string) => {
    if (citySearchTimer.current) clearTimeout(citySearchTimer.current);
    const query = keyword.trim();
    const seq = ++citySearchSeq.current;
    if (query.length < CITY_SEARCH_MIN_LENGTH || hasQueryLink(query)) {
      setCityOptions([]);
      setCitySearching(false);
      return;
    }
    setCitySearching(true);
    // 先清掉上一轮的候选：新关键词还在防抖/请求中时，旧候选已经和输入对不上，
    // 留着它会让用户误选到上一个城市的建议
    setCityOptions([]);
    citySearchTimer.current = setTimeout(() => {
      searchCities(query)
        .then((cities) => {
          if (seq === citySearchSeq.current) setCityOptions(cities);
        })
        .catch(() => {
          // 补全只是锦上添花：请求失败既不弹错也不禁用手输，用户仍可把城市名打完
          if (seq === citySearchSeq.current) setCityOptions([]);
        })
        .finally(() => {
          if (seq === citySearchSeq.current) setCitySearching(false);
        });
    }, CITY_SEARCH_DEBOUNCE_MS);
  };

  const citySelectOptions = cityOptions.map((city) => ({
    value: city.name,
    label: (
      <span className="plan3-city-option">
        {city.name}
        {city.source === 'amap' && (
          <Tag className="plan3-city-option-tag" color="blue" bordered={false}>
            在线
          </Tag>
        )}
      </span>
    ),
  }));

  return (
    <div className="plan3-step-body">
      {parsedPrompt?.matched && (
        <div className="plan3-parsed" data-testid="planner-parsed">
          <div className="plan3-parsed-head">
            <b>已识别</b>
            <span>这些字段已经填好，核对或修改后继续</span>
            <span className="plan3-spacer" />
            <Button size="small" type="text" onClick={onClearParsed}>
              清除并手动填写
            </Button>
          </div>
          <div className="plan3-chips">
            {parsedParts.map((part) => (
              <span key={part} className="plan3-chip">
                {part}
              </span>
            ))}
          </div>
          {parsedHints.length > 0 && (
            <ul className="plan3-hints">
              {parsedHints.map((hint) => (
                <li key={hint}>
                  <WarningOutlined aria-hidden="true" /> {hint}
                </li>
              ))}
            </ul>
          )}
        </div>
      )}

      {form.days != null &&
        form.startDate &&
        form.endDate &&
        form.days !== spanDays(form.startDate, form.endDate) && (
          <div className="plan3-conflict" role="alert">
            天数与日期对不上，请确认保留哪一项
            <div className="plan3-chips">
              <Button size="small" onClick={() => patch({ days: null })}>
                按日期，共 {spanDays(form.startDate, form.endDate)} 天
              </Button>
              <Button size="small" onClick={() => patch({ startDate: null, endDate: null })}>
                只保留 {form.days} 天
              </Button>
            </div>
          </div>
        )}
      <div className="plan3-sec">
        <div className="plan3-sec-head">
          <b>目的地</b>
          <span className="plan3-required">必填</span>
          <span>城市或地区，例如「东京」「云南大理」</span>
        </div>
        <div className="plan3-row">
          <div className="plan3-field-grow">
            <AutoComplete
              className="plan3-city-search"
              value={form.destination}
              options={citySelectOptions}
              // 候选由后端按「前缀优先、其次包含」算好，前端不再二次过滤（在线候选名可能与输入不同形）
              filterOption={false}
              maxLength={60}
              notFoundContent={citySearching ? '正在搜索城市…' : null}
              onSearch={searchCity}
              onChange={(value) => patch({ destination: value ?? '' })}
            >
              {/* 自定义输入框：外观与原 Input 完全一致，同时保留 antd AutoComplete 的下拉交互 */}
              <Input
                data-testid="planner-destination"
                placeholder="目的地，例如：东京、巴黎、伦敦"
              />
            </AutoComplete>
          </div>
        </div>
      </div>

      <div className="plan3-sec">
        <div className="plan3-sec-head">
          <b>出发地</b>
          <span>出发城市或地区，用于交通与提醒口径，可不填</span>
        </div>
        <div className="plan3-row">
          <div className="plan3-field-grow">
            <AutoComplete
              className="plan3-city-search"
              value={form.origin}
              options={citySelectOptions}
              filterOption={false}
              maxLength={60}
              notFoundContent={citySearching ? '正在搜索城市…' : null}
              onSearch={searchCity}
              onChange={(value) => patch({ origin: value ?? '' })}
            >
              <Input
                data-testid="planner-origin"
                placeholder="出发地，可不填，例如：上海、虹桥机场"
                allowClear
              />
            </AutoComplete>
          </div>
        </div>
      </div>

      <div className="plan3-sec">
        <div className="plan3-sec-head">
          <b>出行时间</b>
          <span className="plan3-required">必填</span>
          <span>旅行天数或具体日期，至少给一个</span>
        </div>
        <div className="plan3-row">
          <Radio.Group
            value={timeMode}
            onChange={(e) =>
              patch(
                e.target.value === 'dates'
                  ? {
                      days: null,
                      startDate: form.startDate ?? dayjs().format('YYYY-MM-DD'),
                      endDate: form.endDate ?? dayjs().add(2, 'day').format('YYYY-MM-DD'),
                    }
                  : { startDate: null, endDate: null, days: form.days ?? 3 },
              )
            }
            optionType="button"
            buttonStyle="solid"
            options={[
              { value: 'days', label: '旅行天数' },
              { value: 'dates', label: '具体日期' },
            ]}
          />
          {timeMode === 'days' ? (
            <InputNumber
              data-testid="planner-days"
              min={1}
              max={30}
              value={form.days ?? undefined}
              placeholder="几天？"
              addonAfter="天"
              className="plan3-num"
              onChange={(v) => patch({ days: v ?? null })}
            />
          ) : (
            <DatePicker.RangePicker
              value={
                form.startDate && form.endDate
                  ? ([dayjs(form.startDate), dayjs(form.endDate)] as [Dayjs, Dayjs])
                  : null
              }
              onChange={(range) =>
                patch({
                  days: null,
                  startDate: range?.[0]?.format('YYYY-MM-DD') ?? null,
                  endDate: range?.[1]?.format('YYYY-MM-DD') ?? null,
                })
              }
            />
          )}
        </div>
      </div>

      <div className="plan3-sec">
        <div className="plan3-sec-head">
          <b>同行人员</b>
          <span>成人和儿童合计最多 20 人</span>
        </div>
        <div className="plan3-chips">
          {COMPANION_CHIPS.map((c) => (
            <button
              type="button"
              key={c.key}
              aria-pressed={effectiveCompanion(form) === c.key}
              className={`plan3-chip-btn ${effectiveCompanion(form) === c.key ? 'on' : ''}`}
              disabled={c.key === 'alone' && form.adults + form.kids > 1}
              onClick={() => patch({ companion: c.key })}
            >
              {c.label}
            </button>
          ))}
        </div>
        <div className="plan3-row">
          <span className="plan3-label">成人</span>
          <InputNumber
            data-testid="planner-adults"
            min={1}
            max={20}
            value={form.adults}
            className="plan3-num-sm"
            onChange={(v) => patch({ adults: v ?? 1 })}
          />
          <span className="plan3-label">儿童</span>
          <InputNumber
            data-testid="planner-kids"
            min={0}
            max={19}
            value={form.kids}
            className="plan3-num-sm"
            onChange={(v) => patch({ kids: v ?? 0 })}
          />
        </div>
      </div>
    </div>
  );
}
