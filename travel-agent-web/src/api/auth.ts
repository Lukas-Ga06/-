import { request } from './client';
import type { components } from './generated/schema';
import { useAuthStore } from '../store/authStore';
import type { AuthResp, ProfileResp } from '../types/trip';

/** 账号级数据导出的响应体（字段由后端契约生成，见 docs/api/openapi.json） */
export type AccountExport = components['schemas']['AccountExport'];

export function loginApi(username: string, password: string): Promise<AuthResp> {
  return request<AuthResp>({ url: '/auth/login', method: 'post', data: { username, password } });
}

export function registerApi(
  username: string,
  password: string,
  nickname: string,
): Promise<AuthResp> {
  return request<AuthResp>({
    url: '/auth/register',
    method: 'post',
    data: { username, password, nickname },
  });
}

/** 凭 httpOnly Cookie 恢复登录态（页面刷新后内存里的 user 已丢失） */
export function meApi(): Promise<AuthResp> {
  return request<AuthResp>({ url: '/auth/me' });
}

/** 更新昵称 / 简介（V41）：字段为 null 表示不改，空串表示清空 */
export function updateProfileApi(payload: {
  nickname?: string | null;
  bio?: string | null;
}): Promise<ProfileResp> {
  return request<ProfileResp>({ url: '/auth/me', method: 'put', data: payload });
}

/** 上传头像（V41）：前端裁剪后以 JPEG 提交，服务端限制 2MB、不计照片配额 */
export function uploadAvatarApi(file: File): Promise<ProfileResp> {
  const form = new FormData();
  form.append('file', file);
  return request<ProfileResp>({ url: '/auth/me/avatar', method: 'post', data: form });
}

/** 删除头像（V41）：清 avatar_key 并在事务提交后删对象，幂等 */
export function deleteAvatarApi(): Promise<ProfileResp> {
  return request<ProfileResp>({ url: '/auth/me/avatar', method: 'delete' });
}

/**
 * 注销账号：DELETE /auth/me，body 需要当前密码二次确认。
 *
 * 密码错误时后端返回 401。这不是「登录态失效」，必须标记 skipAuthRedirect，
 * 否则 401 拦截器会把正在注销的用户直接踢下线、跳登录页。
 * 删除成功由后端级联清理行程/照片/会话与派生数据并清 Cookie。
 */
export function deleteAccountApi(password: string): Promise<void> {
  return request<void>({
    url: '/auth/me',
    method: 'delete',
    data: { password },
    skipAuthRedirect: true,
  });
}

/** 服务端登出：清掉浏览器里的登录 Cookie */
export function logoutApi(): Promise<void> {
  return request<void>({ url: '/auth/logout', method: 'post' });
}

/**
 * 导出本人全部可见数据（GET /auth/me/export）。
 *
 * 只读操作：不会删除或修改任何数据，也不改变登录态。后端有独立且较严的限流桶
 * （默认 5 分钟 3 次），429 时提示稍后再试即可，不能当成登录失效。
 */
export function exportAccountDataApi(): Promise<AccountExport> {
  return request<AccountExport>({ url: '/auth/me/export' });
}

/** UI 登出：先清本地登录态，再把服务端注销当作 best-effort；导航由调用方处理 */
export async function signOut(): Promise<void> {
  // 本地身份必须立即失效：服务端注销慢或失败，都不能让界面停留在「已登录」
  useAuthStore.getState().logout();
  try {
    await logoutApi();
  } catch {
    // Cookie 可能已失效（401 会触发拦截器登出）或网络不可达，本地已登出即可
  }
}
