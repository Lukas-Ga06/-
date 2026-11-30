/**
 * 行程身份色：同一城市在列表、时间线、足迹条上保持同一颜色。
 *
 * 只返回 CSS 变量（不返回 hex），这样暗色主题直接跟随 tokens.css；
 * 未登记的城市按稳定 seed（行程 id）轮换，同一条行程刷新后颜色不变。
 */
const CITY_COLORS = [
  'var(--city-green)',
  'var(--city-blue)',
  'var(--city-purple)',
  'var(--city-orange)',
  'var(--city-red)',
];

const KNOWN_CITY_COLORS: Record<string, string> = {
  成都: 'var(--city-green)',
  杭州: 'var(--city-blue)',
  上海: 'var(--city-blue)',
  重庆: 'var(--city-purple)',
  南京: 'var(--city-purple)',
  厦门: 'var(--city-orange)',
  北京: 'var(--city-red)',
  西安: 'var(--city-red)',
};

export function cityColor(city?: string | null, seed = 0): string {
  const key = (city ?? '').trim();
  return KNOWN_CITY_COLORS[key] ?? CITY_COLORS[Math.abs(seed) % CITY_COLORS.length];
}

/** 行程封面色：身份色到近黑的低饱和渐变，不依赖照片资源 */
export function cityCover(color: string): string {
  return `linear-gradient(150deg, ${color} 0%, #15171a 155%)`;
}
