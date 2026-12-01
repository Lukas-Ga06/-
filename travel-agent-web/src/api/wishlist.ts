import { get, request } from './client';
import type {
  Wishlist,
  WishlistFulfillPayload,
  WishlistPayload,
  WishlistStatus,
} from '../types/wishlist';

/** 心愿单列表：status 省略时返回全部，创建时间倒序 */
export function listWishlists(status?: WishlistStatus): Promise<Wishlist[]> {
  return get<Wishlist[]>('/wishlist', status ? { status } : undefined);
}

export function createWishlist(payload: WishlistPayload): Promise<Wishlist> {
  return request<Wishlist>({ url: '/wishlist', method: 'post', data: payload });
}

export function updateWishlist(id: number, payload: Partial<WishlistPayload>): Promise<Wishlist> {
  return request<Wishlist>({ url: `/wishlist/${id}`, method: 'put', data: payload });
}

export function deleteWishlist(id: number): Promise<void> {
  return request<void>({ url: `/wishlist/${id}`, method: 'delete' });
}

export function archiveWishlist(id: number): Promise<Wishlist> {
  return request<Wishlist>({ url: `/wishlist/${id}/archive`, method: 'post' });
}

/** 实现心愿：生成一条手工足迹并回写关联；重复调用 409 */
export function fulfillWishlist(
  id: number,
  payload: WishlistFulfillPayload = {},
): Promise<Wishlist> {
  return request<Wishlist>({ url: `/wishlist/${id}/fulfill`, method: 'post', data: payload });
}
