import { Component } from 'react';
import type { ErrorInfo, ReactNode } from 'react';

interface Props {
  children: ReactNode;
}

interface State {
  error: Error | null;
}

/**
 * 路由级错误边界：任何页面渲染异常都不再白屏整站，
 * 而是给出可恢复的兜底界面（刷新重置该边界）。
 * key 由外层按 pathname 提供，切换页面自动复位。
 *
 * 兜底界面用本地标记 + CSS 实现（不引 antd Result/Button）：
 * 这是首屏必需的组件，但它只在渲染异常时才有内容，
 * 不该为两个按钮和一段文案把 antd 的 Result 及其图标/样式带进主包。
 */
export default class ErrorBoundary extends Component<Props, State> {
  state: State = { error: null };

  static getDerivedStateFromError(error: Error): State {
    return { error };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('页面渲染异常', error, info.componentStack);
  }

  render() {
    if (this.state.error) {
      return (
        <div className="route-error" role="alert">
          <h1 className="route-error-title">页面出错了</h1>
          <p className="route-error-subtitle">
            {this.state.error.message || '页面渲染时发生异常，刷新后即可恢复'}
          </p>
          <button
            type="button"
            className="route-error-action"
            onClick={() => window.location.reload()}
          >
            刷新页面
          </button>
        </div>
      );
    }
    return this.props.children;
  }
}
