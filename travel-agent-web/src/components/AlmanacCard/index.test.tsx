// @vitest-environment happy-dom
import { afterEach, describe, expect, it } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import AlmanacCard from './index';
import type { AlmanacInfo } from '../../types/almanac';

afterEach(cleanup);

const DISCLAIMER = '黄历仅作传统文化参考，不构成交通、天气或安全判断依据。';

function almanac(patch: Partial<AlmanacInfo> = {}): AlmanacInfo {
  return {
    solarDate: '2026-12-03',
    lunarDate: '二〇二六年十月廿五',
    ganzhi: '丙午年 己亥月 辛亥日',
    suitable: ['祭祀', '出行', '祈福'],
    unsuitable: ['开市', '动土'],
    travelAdvice: '宜出行',
    source: 'lunar-java（本地计算）',
    disclaimer: DISCLAIMER,
    ...patch,
  };
}

describe('AlmanacCard', () => {
  it('渲染日期、农历、干支、出行项、宜/忌、来源与免责提示', () => {
    render(<AlmanacCard almanac={almanac()} />);

    expect(screen.getByTestId('almanac-card')).toBeTruthy();
    expect(screen.getByText('2026年12月3日')).toBeTruthy();
    expect(screen.getByText('农历 二〇二六年十月廿五')).toBeTruthy();
    expect(screen.getByText('丙午年 己亥月 辛亥日')).toBeTruthy();
    expect(screen.getByTestId('almanac-travel-advice')).toBeTruthy();
    expect(screen.getByText('宜出行')).toBeTruthy();
    expect(screen.getByText('来源：lunar-java（本地计算）')).toBeTruthy();
    // 免责提示必须原样出现，不能被改写或省略
    expect(screen.getByText(DISCLAIMER)).toBeTruthy();
  });

  it('宜/忌词条原样逐条展示，保持后端顺序', () => {
    render(<AlmanacCard almanac={almanac()} />);

    const suitable = screen.getByTestId('almanac-suitable');
    expect(suitable.textContent).toContain('祭祀');
    expect(suitable.textContent).toContain('出行');
    expect(suitable.textContent).toContain('祈福');
    expect(suitable.textContent?.indexOf('祭祀')).toBeLessThan(
      suitable.textContent?.indexOf('出行') ?? 0,
    );
    expect(screen.getByTestId('almanac-unsuitable').textContent).toContain('开市');
    // 不把宜/忌缩写成「吉 / 凶」判断
    expect(screen.queryByText('吉')).toBeNull();
    expect(screen.queryByText('凶')).toBeNull();
  });

  it('宜/忌列表为空时明确写「无」，不渲染空壳', () => {
    render(<AlmanacCard almanac={almanac({ suitable: [], unsuitable: [] })} />);

    expect(screen.getByTestId('almanac-suitable').textContent).toContain('无');
    expect(screen.getByTestId('almanac-unsuitable').textContent).toContain('无');
  });

  it('可选字段缺失时不渲染对应行，也不编造来源或免责声明', () => {
    render(
      <AlmanacCard
        almanac={almanac({
          ganzhi: null,
          travelAdvice: null,
          source: null,
          disclaimer: null,
        })}
      />,
    );

    expect(screen.queryByTestId('almanac-travel-advice')).toBeNull();
    expect(screen.queryByText(/来源：/)).toBeNull();
    expect(screen.queryByText(/传统文化参考/)).toBeNull();
    expect(screen.getByText('2026年12月3日')).toBeTruthy();
  });
});
