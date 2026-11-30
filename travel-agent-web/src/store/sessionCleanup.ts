/**
 * 登出 / 换账号时的**统一客户端清理入口**。
 *
 * 为什么需要它：登录态的权威在服务端 Cookie，但界面状态活在多个 zustand store
 * 与 localStorage 里（对话与待确认方案、行程列表与详情、跨页选中上下文、
 * 规划草稿、离线待同步队列）。登出只清 authStore 的话，同一浏览器换账号后
 * 下一个人会看到上一个人的聊天记录、行程标题，甚至被问「恢复上次未完成规划？」。
 *
 * 结构：各 store 在自己的模块初始化时用 `registerSessionCleanup()` 登记清理动作，
 * 这里只负责「按登记顺序执行 + 清与 store 无关的持久化 key」。
 * 这样 authStore（首屏）不必静态 import 对话/行程/离线队列 store，
 * 那些只服务懒加载页面的模块不会因为「登出时要清它」被拖进首屏主包。
 * 未加载的 store 没有内存状态可清，它的持久化数据由下面清 key 的步骤负责。
 *
 * 约束：
 * - 只清本地状态，不发请求（登出接口由 authStore 自己负责）；
 * - 每个清理都单独 try/catch：任一存储不可用（隐私模式、配额满）都不能阻断登出；
 * - 接口 401 的强制登出也走这里（见 api/client.ts 的拦截器 → authStore.logout）。
 */
import { clearDraft } from '../pages/Planner/planDraft';
import { writeQueue } from '../lib/statusQueue';

type SessionCleanup = () => void;

const cleanups: SessionCleanup[] = [];

/** 由各 store 在模块初始化时调用；清理动作必须幂等（迁移/HMR 可能重复登记） */
export function registerSessionCleanup(cleanup: SessionCleanup): void {
  cleanups.push(cleanup);
}

export function clearClientSession(): void {
  // 顺序无关，但都必须在登出返回前完成：登出后立刻登录时没有「稍后清理」的窗口
  for (const cleanup of cleanups) safely(cleanup);
  // 草稿与离线队列是 localStorage 里的全局 key（不区分用户），必须显式删，
  // 否则下一个人会被提示恢复上一个人的草稿，离线队列还会以新用户身份重放。
  // 这两个 key 与 store 是否加载无关，所以不走登记表。
  safely(() => clearDraft());
  safely(() => writeQueue([]));
}

function safely(run: () => void): void {
  try {
    run();
  } catch {
    // 隐私模式下 storage 抛错是已知边界：清理失败也不能让登出卡住
  }
}
