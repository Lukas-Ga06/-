/** 心愿单（V40）前端契约，字段与后端 WishlistDtos 对齐。 */
import type { FootprintPayload } from './footprint';

/** pending = 待实现；fulfilled = 已生成足迹；archived = 已归档 */
export type WishlistStatus = 'pending' | 'fulfilled' | 'archived';

export interface Wishlist {
  id: number;
  title: string;
  destination?: string | null;
  note?: string | null;
  targetYear?: number | null;
  status: WishlistStatus | string;
  /** 生成的手工足迹 id；未实现或已删除足迹时为空 */
  footprintId?: number | null;
  createdAt?: string | null;
  fulfilledAt?: string | null;
}

export interface WishlistPayload {
  title: string;
  destination?: string | null;
  note?: string | null;
  targetYear?: number | null;
}

/** fulfill 可覆盖足迹字段；缺省字段由服务端用心愿值兜底 */
export type WishlistFulfillPayload = Partial<FootprintPayload>;
