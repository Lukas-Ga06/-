import { registerMap } from 'echarts/core';
import { MapChart } from 'echarts/charts';
import { GeoComponent, VisualMapComponent } from 'echarts/components';
import { echarts } from './echarts';

/**
 * 地图系列的按需注册（M4）：只在地图组件动态 import 时加载，避免把地图模块塞进首屏
 * 或基础 echarts chunk（基础 chunk 有 600KB 预算）。基础实例仍是 `lib/echarts` 的同一个。
 */
echarts.use([MapChart, GeoComponent, VisualMapComponent]);

export { echarts, registerMap };
