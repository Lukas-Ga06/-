/**
 * 路由懒加载占位：只依赖 CSS 的旋转指示器，不引入 antd Spin。
 * 首屏（Suspense fallback）与旧 /assistant 路由都复用它。
 */
export default function RouteLoading() {
  return (
    <div className="route-loading" role="status" aria-label="加载中">
      <span className="route-loading-spinner" aria-hidden="true" />
    </div>
  );
}
