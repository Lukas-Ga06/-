/// <reference types="node" />
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { PROVINCES } from './provinces';

/** 仓库内省级 GeoJSON（E5 已入库，测试不触网） */
const GEO_PATH = fileURLToPath(
  new URL('../../../public/geo/china-provinces.json', import.meta.url),
);

/** 提取 GeoJSON 里省级要素的 name；九段线要素（100000_JD）没有 name，不算省份 */
function geoProvinceNames(raw: string): string[] {
  const parsed: unknown = JSON.parse(raw);
  const features = (parsed as { features?: unknown }).features;
  if (!Array.isArray(features)) return [];
  const names: string[] = [];
  for (const feature of features) {
    const properties = (feature as { properties?: { level?: unknown; name?: unknown } } | null)
      ?.properties;
    if (properties?.level !== 'province') continue;
    if (typeof properties.name !== 'string' || properties.name.trim() === '') continue;
    names.push(properties.name);
  }
  return names;
}

describe('PROVINCES 与 GeoJSON 省级要素名一致', () => {
  it('34 个省名双向完全一致（GeoJSON 变更或常量改了都会在这里列出差集）', () => {
    const geo = new Set(geoProvinceNames(readFileSync(GEO_PATH, 'utf8')));
    const names = new Set<string>(PROVINCES);
    const missingInGeo = PROVINCES.filter((name) => !geo.has(name));
    const missingInConstants = [...geo].filter((name) => !names.has(name));

    expect(PROVINCES, 'PROVINCES 应为 34 个省级行政区').toHaveLength(34);
    expect(geo.size, 'GeoJSON 省级要素应为 34 个（九段线不计）').toBe(34);
    expect(missingInGeo, `PROVINCES 有、GeoJSON 缺：${missingInGeo.join('、') || '无'}`).toEqual(
      [],
    );
    expect(
      missingInConstants,
      `GeoJSON 有、PROVINCES 缺：${missingInConstants.join('、') || '无'}`,
    ).toEqual([]);
  });
});
