import { useEffect } from 'react';
import { App as AntApp, ConfigProvider, theme as antdTheme } from 'antd';
import zhCN from 'antd/locale/zh_CN';
import App from './App';
import { applyTheme, useThemeStore } from './store/themeStore';

/** antd 与自定义样式共用同一套色值：改色板时两处一起改 */
const PALETTE = {
  light: {
    colorBgLayout: '#f5f6f8',
    colorBgContainer: '#ffffff',
    colorText: '#15171a',
    colorTextSecondary: '#626a75',
    // AA：辅助文本在白底 4.83:1，用于登录条款、次要说明
    colorTextTertiary: '#6b7280',
    colorBorder: '#e3e6ea',
    colorBorderSecondary: '#eef0f3',
    // 主操作是近黑；白字落在 #15171a 上对比度 17:1
    colorPrimary: '#15171a',
    colorTextLightSolid: '#ffffff',
    colorLink: '#15171a',
    colorLinkHover: '#157a4b',
  },
  dark: {
    colorBgLayout: '#0f1115',
    colorBgContainer: '#161920',
    colorText: '#e8eaee',
    colorTextSecondary: '#aeb6c3',
    colorTextTertiary: '#8992a3',
    colorBorder: '#262b35',
    colorBorderSecondary: '#1f242d',
    colorPrimary: '#e8eaee',
    colorTextLightSolid: '#15171a',
    colorLink: '#e8eaee',
    colorLinkHover: '#7ee0a3',
  },
};

/** 应用根：主题令牌 + antd 语言包 + 全局 App 容器 */
export default function Root() {
  const mode = useThemeStore((s) => s.mode);
  const dark = mode === 'dark';

  // 与 index.html 的首帧预设保持一致：切换时同步到 <html data-theme>
  useEffect(() => {
    applyTheme(mode);
  }, [mode]);

  return (
    <ConfigProvider
      locale={zhCN}
      theme={{
        algorithm: dark ? antdTheme.darkAlgorithm : antdTheme.defaultAlgorithm,
        token: {
          ...PALETTE[mode],
          colorInfo: dark ? '#7cb0ff' : '#2f6fd6',
          colorSuccess: dark ? '#4ade80' : '#1e9e62',
          colorWarning: dark ? '#fbbf24' : '#b45309',
          colorError: dark ? '#f87171' : '#c9362b',
          borderRadius: 8,
          fontSize: 14,
          controlHeight: 36,
          controlHeightSM: 32,
          controlHeightLG: 40,
          fontFamily:
            '-apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif',
          boxShadowSecondary: dark
            ? '0 4px 12px rgba(0, 0, 0, 0.45)'
            : '0 4px 12px rgba(16, 24, 40, 0.08)',
        },
        components: {
          Button: { fontWeight: 600, primaryShadow: 'none', defaultShadow: 'none' },
          Card: { borderRadiusLG: 12 },
          Modal: { borderRadiusLG: 16 },
          Drawer: { borderRadiusLG: 16 },
          Segmented: { itemSelectedBg: PALETTE[mode].colorBgContainer },
          Progress: { defaultColor: dark ? '#4ade80' : '#1e9e62' },
          Tooltip: {
            colorBgSpotlight: dark ? 'rgba(232, 234, 238, 0.92)' : 'rgba(21, 23, 26, 0.92)',
          },
          Table: { headerBg: PALETTE[mode].colorBgLayout },
        },
      }}
    >
      <AntApp>
        <App />
      </AntApp>
    </ConfigProvider>
  );
}
