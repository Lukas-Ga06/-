# 省级地理边界素材

| 文件 | 来源 | 下载日期 | 体积 |
| --- | --- | --- | --- |
| `china-provinces.json` | 阿里 DataV.GeoAtlas `areas_v3` 省级边界：<https://geo.datav.aliyun.com/areas_v3/bound/100000_full.json> | 2026-11-30 | 582,522 字节 |

## 内容

- `FeatureCollection`，共 **35** 个要素：
  - 34 个省级要素（`properties.name` / `properties.adcode` / `properties.level = "province"`），含港澳台；
  - 1 条九段线边界（`name` 为空、`adcode = "100000_JD"`）。
- 坐标是 GCJ-02（高德坐标系），与高德底图一致；不用于 GPS 定位换算。

## 用法约定

- 放 `public/` 而不是 `src/assets/`：消费方（echarts 省份地图）**运行时 `fetch('/geo/china-provinces.json')`
  再 `registerMap`，不 `import`**——不进 bundle，也不占 `build:check` 的包体预算。
- 联网只发生在更新素材这一次。组件测试与构建一律读本地文件或 fixture，不得访问上述地址（R6）。
- 素材是第三方数据，替换前先核对省级要素数（34）与 `level` 字段；更新时同步改本文件的下载日期与体积。