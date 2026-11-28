import type { ItineraryItem, RouteLeg, TripPlace } from '../../types/trip';
import type { ThemeMode } from '../../store/themeStore';

/**
 * 地图抽象层：行程地图当前由高德 JS API 实现。
 * 若需替换地图服务商，只需实现该接口。
 *
 * 坐标契约：所有实现接收并回传 **WGS-84**（与 OSM/MapLibre/GPS 一致）；
 * 服务商自己的坐标系（如高德 GCJ-02）在实现内部转换，调用方无需感知。
 */
export interface MapProvider {
  /**
   * 初始化地图。
   * onBaseMapStatus：底图瓦片加载结果的回调——收到 'ok' 后不再回调；
   * 'failed' 表示多次尝试均失败（弱网/外网受限），外层可据此提示降级。
   */
  init(container: HTMLDivElement, onBaseMapStatus?: (status: 'ok' | 'failed') => void): void;
  /** 渲染行程点位与路线；focusDay 为 null 时展示全部天；places 是行程地点库的独立标记 */
  render(
    items: ItineraryItem[],
    focusDay: number | null,
    routeLegs?: RouteLeg[],
    places?: TripPlace[],
  ): void;
  flyTo(lat: number, lng: number, zoom?: number): void;
  /**
   * 选中投影：高亮该条行程项的标记并平移过去，`null` 清除高亮。
   * 约定：**不重绘地图、不改缩放**——选中一条安排不该重置用户的缩放与视角。
   */
  select(itemId: number | null): void;
  destroy(): void;

  /**
   * 可选扩展：点击标记后回调。
   * 标记是命令式 DOM，点击事件的绑定在实现内部；调用方只关心「用户点了哪一条」。
   */
  onMarkerSelect?: (item: ItineraryItem) => void;

  /** 可选扩展：3D 沿行程自动巡航（相机依次飞越当天各点） */
  startTour?(items: ItineraryItem[]): void;
  stopTour?(): void;
  /** 可选扩展：倾斜 3D 视角开关 */
  setPitched?(pitched: boolean): void;
  /** 可选扩展：切换底图主题（暗色底图），不重建地图 */
  setTheme?(theme: ThemeMode): void;
  /**
   * 可选扩展：容器尺寸变化后重算画布。
   * 侧栏 keep-alive 用 visibility 隐藏面板，窗口在隐藏期间变化时地图收不到，
   * 切回可见后必须校正一次，否则会出现「地图只画了左上角一块」。
   */
  resize?(): void;
}
