import { useEffect, useRef, useState } from 'react';
import { Input, Select, Tag } from 'antd';
import { listTags } from '../../api/footprint';
import type { FootprintYearCount, TagSuggestion } from '../../types/footprint';
import { PROVINCES } from './provinces';

export interface FootprintFilterValues {
  year?: number;
  keyword?: string;
  province?: string;
  city?: string;
  tripId?: number;
  tag?: string;
}

interface Props {
  values: FootprintFilterValues;
  years: FootprintYearCount[];
  onChange: (patch: Partial<FootprintFilterValues>) => void;
}

const PROVINCE_OPTIONS = PROVINCES.map((name) => ({ value: name, label: name }));

const KEYWORD_DEBOUNCE_MS = 300;

/**
 * 筛选栏是受控组件：所有生效值都来自 URL（记录页解析后传入），本组件只保留两个文本输入的草稿。
 *
 * 草稿是「URL 是筛选唯一数据源」的一处例外，原因有两个：
 * 1) 输入框若直接受 URL 控制，每敲一个字都要写一次 URL 并触发一次列表请求；
 * 2) 受控值与输入法组合态互相打断（中文输入法提交前 URL 里还是旧值）。
 * 因此草稿本地即时更新，稳定 300ms 后才回调 onChange 写回 URL；URL 侧真正变化时
 * （分享链接、前进后退、清空筛选）再把草稿同步回来，比较后再 set，避免覆盖正在输入的内容。
 */
export default function FootprintFilters({ values, years, onChange }: Props) {
  const [keywordDraft, setKeywordDraft] = useState(values.keyword ?? '');
  const [cityDraft, setCityDraft] = useState(values.city ?? '');
  const [tagOptions, setTagOptions] = useState<TagSuggestion[]>([]);
  const keywordTimer = useRef<number | null>(null);

  useEffect(() => {
    let cancelled = false;
    listTags()
      .then((rows) => {
        if (!cancelled) setTagOptions(rows);
      })
      .catch(() => {
        // 联想只是筛选辅助：加载失败时保留手填 URL 的能力，不弹全局错误
        console.warn('[footprint] 标签联想加载失败，筛选栏暂不展示候选');
      });
    return () => {
      cancelled = true;
    };
  }, []);

  useEffect(() => {
    const next = values.keyword ?? '';
    // eslint-disable-next-line react-hooks/set-state-in-effect -- 草稿跟随 URL 的显式变化（分享链接 / 前进后退 / 清空筛选），比较后再 set 不会覆盖正在输入的内容；本地草稿正是「URL 唯一数据源」的既定例外
    setKeywordDraft((prev) => (prev === next ? prev : next));
  }, [values.keyword]);

  useEffect(() => {
    const next = values.city ?? '';
    // eslint-disable-next-line react-hooks/set-state-in-effect -- 同上：城市草稿只在 URL 值真正变化时同步，避免回车/清空后输入被回填
    setCityDraft((prev) => (prev === next ? prev : next));
  }, [values.city]);

  useEffect(
    () => () => {
      if (keywordTimer.current !== null) window.clearTimeout(keywordTimer.current);
    },
    [],
  );

  const changeKeyword = (value: string) => {
    setKeywordDraft(value);
    if (keywordTimer.current !== null) window.clearTimeout(keywordTimer.current);
    keywordTimer.current = window.setTimeout(() => {
      keywordTimer.current = null;
      const next = value.trim();
      if (next === (values.keyword ?? '')) return;
      onChange({ keyword: next || undefined });
    }, KEYWORD_DEBOUNCE_MS);
  };

  const commitCity = (raw: string) => {
    const next = raw.trim();
    setCityDraft(next);
    if (next === (values.city ?? '')) return;
    onChange({ city: next || undefined });
  };

  return (
    <div className="fpr-filters" data-testid="records-filters">
      <Select
        className="fpr-filter-year"
        aria-label="按年份筛选"
        placeholder="全部年份"
        allowClear
        value={values.year !== undefined ? String(values.year) : undefined}
        options={years.map((entry) => ({
          value: String(entry.year),
          label: `${entry.year} 年（${entry.count} 条）`,
        }))}
        onChange={(value?: string) => onChange({ year: value ? Number(value) : undefined })}
      />

      <Input
        className="fpr-filter-keyword"
        aria-label="按关键词筛选"
        placeholder="搜地点 / 城市 / 备注"
        allowClear
        value={keywordDraft}
        onChange={(event) => changeKeyword(event.target.value)}
      />

      <Select
        className="fpr-filter-province"
        aria-label="按省份筛选"
        placeholder="全部省份"
        allowClear
        value={values.province}
        options={PROVINCE_OPTIONS}
        onChange={(value?: string) => onChange({ province: value })}
      />

      <Select
        className="fpr-filter-tag"
        aria-label="按标签筛选"
        placeholder="全部标签"
        allowClear
        showSearch
        optionFilterProp="label"
        value={values.tag}
        options={tagOptions.map((tag) => ({
          value: tag.name,
          label: tag.usageCount > 0 ? `${tag.name}（${tag.usageCount}）` : tag.name,
        }))}
        onChange={(value?: string) => onChange({ tag: value })}
      />

      <Input.Search
        className="fpr-filter-city"
        aria-label="按城市筛选"
        placeholder="城市"
        allowClear
        value={cityDraft}
        onChange={(event) => {
          const value = event.target.value;
          setCityDraft(value);
          // allowClear / 退格清空：立即写回空值，不用等回车
          if (value.trim() === '' && values.city !== undefined) onChange({ city: undefined });
        }}
        onSearch={commitCity}
      />

      {values.tripId !== undefined ? (
        <Tag
          className="fpr-filter-trip"
          closable
          data-testid="records-trip-filter"
          onClose={(event) => {
            // Tag 默认会先把自己从 DOM 里摘掉；筛选值以 URL 为准，这里只负责改 URL
            event.preventDefault();
            onChange({ tripId: undefined });
          }}
        >
          行程 #{values.tripId}
        </Tag>
      ) : null}
    </div>
  );
}
