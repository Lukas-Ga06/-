// @vitest-environment happy-dom
import { useState } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import PlanStepBasics from './PlanStepBasics';
import { emptyPlanForm, type PlanFormState } from '../planForm';

/** 目的地补全 API 替身：行为测试只关心「何时请求、如何用结果」，不触网 */
const cityApi = vi.hoisted(() => ({ searchCities: vi.fn() }));

vi.mock('../../../api/city', () => ({ searchCities: cityApi.searchCities }));

interface HarnessProps {
  onChange: (destination: string) => void;
  /** 出发地改动回调（可选）：验证出发地输入的回传行为 */
  onOriginChange?: (origin: string) => void;
}

/** 用真实受控表单包一层：验证的是「输入 → 补全 → 回填」的完整行为，而不是 mock 的 patch */
function Harness({ onChange, onOriginChange }: HarnessProps) {
  const [form, setForm] = useState<PlanFormState>(() => ({ ...emptyPlanForm() }));
  const patch = (partial: Partial<PlanFormState>) => {
    setForm((prev) => ({ ...prev, ...partial }));
    if (partial.destination !== undefined) onChange(partial.destination);
    if (partial.origin !== undefined) onOriginChange?.(partial.origin);
  };
  return <PlanStepBasics form={form} patch={patch} parsedPrompt={null} onClearParsed={() => {}} />;
}

const destinationInput = () => screen.getByTestId('planner-destination') as HTMLInputElement;

function renderStep(onChange: (destination: string) => void = () => {}) {
  return render(<Harness onChange={onChange} />);
}

beforeEach(() => {
  cityApi.searchCities.mockReset();
});

afterEach(() => {
  cleanup();
});

describe('PlanStepBasics · 目的地自由搜索与在线补全', () => {
  it('输入满 2 个字符后防抖 300ms 请求一次，在线候选标「在线」', async () => {
    cityApi.searchCities.mockResolvedValue([
      { name: '乌镇', lat: 30.7447, lng: 120.4875, source: 'amap' },
    ]);
    renderStep();

    fireEvent.change(destinationInput(), { target: { value: '乌镇' } });
    // 防抖窗口内不请求：每敲一个字都外呼会把补全接口打满
    expect(cityApi.searchCities).not.toHaveBeenCalled();

    await waitFor(() => expect(cityApi.searchCities).toHaveBeenCalledWith('乌镇'));
    expect(cityApi.searchCities).toHaveBeenCalledTimes(1);

    // 候选列表在 portal 里，按可见候选节点取（列表还有一份给读屏用的同名节点）
    await screen.findByText('乌镇', { selector: 'span.plan3-city-option' });
    expect(screen.getByText('在线')).toBeTruthy();
  });

  it('连续输入合并成一次请求，用最后一次的关键词', async () => {
    cityApi.searchCities.mockResolvedValue([]);
    renderStep();

    fireEvent.change(destinationInput(), { target: { value: '乌' } });
    fireEvent.change(destinationInput(), { target: { value: '乌镇' } });

    await waitFor(() => expect(cityApi.searchCities).toHaveBeenCalledTimes(1));
    expect(cityApi.searchCities).toHaveBeenCalledWith('乌镇');
  });

  it('不足 2 个字符不发请求', async () => {
    renderStep();

    fireEvent.change(destinationInput(), { target: { value: '乌' } });
    await new Promise((resolve) => setTimeout(resolve, 400));

    expect(cityApi.searchCities).not.toHaveBeenCalled();
  });

  it('改关键词时先清掉旧候选，避免选到上一个城市的建议', async () => {
    cityApi.searchCities
      .mockResolvedValueOnce([{ name: '杭州', lat: null, lng: null, source: 'builtin' }])
      .mockResolvedValueOnce([]);
    renderStep();

    fireEvent.change(destinationInput(), { target: { value: '杭州' } });
    await screen.findByText('杭州', { selector: 'span.plan3-city-option' });
    // 内置候选不带「在线」标签
    expect(screen.queryByText('在线')).toBeNull();

    fireEvent.change(destinationInput(), { target: { value: '乌镇' } });
    expect(screen.queryByText('杭州', { selector: 'span.plan3-city-option' })).toBeNull();

    await waitFor(() => expect(cityApi.searchCities).toHaveBeenLastCalledWith('乌镇'));
  });

  it('选中候选后把城市名回填到目的地', async () => {
    const onChange = vi.fn();
    cityApi.searchCities.mockResolvedValue([
      { name: '石家庄', lat: null, lng: null, source: 'builtin' },
    ]);
    renderStep(onChange);

    fireEvent.change(destinationInput(), { target: { value: '家庄' } });
    const option = await screen.findByText('石家庄', { selector: 'span.plan3-city-option' });

    fireEvent.click(option);

    await waitFor(() => expect(onChange).toHaveBeenCalledWith('石家庄'));
    expect(destinationInput().value).toBe('石家庄');
  });

  it('补全请求失败时静默降级：不弹错、不禁用手输', async () => {
    cityApi.searchCities.mockRejectedValue(new Error('网络错误'));
    const onChange = vi.fn();
    renderStep(onChange);

    fireEvent.change(destinationInput(), { target: { value: '秘境小城' } });
    await waitFor(() => expect(cityApi.searchCities).toHaveBeenCalledWith('秘境小城'));

    expect(destinationInput().value).toBe('秘境小城');
    expect(onChange).toHaveBeenLastCalledWith('秘境小城');
    // 没有候选时下拉不强行弹出「暂无数据」，也不出现任何在线标签
    await waitFor(() => expect(screen.queryByText('在线')).toBeNull());
  });
});

describe('PlanStepBasics · 出发地（可选）', () => {
  it('出发地输入回传 patch，与目的地共用同一套城市补全', async () => {
    cityApi.searchCities.mockResolvedValue([
      { name: '苏州', lat: null, lng: null, source: 'builtin' },
    ]);
    const onOriginChange = vi.fn();
    render(<Harness onChange={() => {}} onOriginChange={onOriginChange} />);

    const originInput = () => screen.getByTestId('planner-origin') as HTMLInputElement;
    expect(originInput().value).toBe('');
    fireEvent.change(originInput(), { target: { value: '苏州' } });

    await waitFor(() => expect(cityApi.searchCities).toHaveBeenCalledWith('苏州'));
    const option = await screen.findByText('苏州', { selector: 'span.plan3-city-option' });
    fireEvent.click(option);

    await waitFor(() => expect(onOriginChange).toHaveBeenCalledWith('苏州'));
    expect(originInput().value).toBe('苏州');
  });
});
