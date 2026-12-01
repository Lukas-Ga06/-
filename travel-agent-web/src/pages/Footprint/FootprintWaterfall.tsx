import { Button, Tag } from 'antd';
import dayjs from 'dayjs';
import { footprintPhotoSrc } from '../../api/footprint';
import { useAccessTicket } from '../../api/ticket';
import { TRANSPORT_MODES } from '../../types/footprint';
import type { Footprint } from '../../types/footprint';

function transportLabel(mode: Footprint['transportMode']): string | null {
  const value = mode?.trim();
  if (!value) return null;
  return TRANSPORT_MODES.find((item) => item.value === value)?.label ?? value;
}

function companionsLabel(companions: number | null | undefined): string | null {
  if (companions == null) return null;
  return companions > 0 ? `同行 ${companions} 人` : '独自';
}

/** 人均花费：没记录时明确写「未记花费」，不按 0 冒充 */
function costLabel(value: number | null | undefined): string {
  if (value == null) return '未记花费';
  return `¥${Number(value).toLocaleString('zh-CN', { maximumFractionDigits: 2 })}/人`;
}

/** 区县 + 城市：两者都缺时整条不渲染，避免只留一个分隔符 */
function regionLabel(item: Footprint): string | null {
  const parts = [item.district?.trim(), item.cityName?.trim()].filter((part): part is string =>
    Boolean(part),
  );
  const unique = parts.filter((part, index) => parts.indexOf(part) === index);
  return unique.length > 0 ? unique.join(' · ') : null;
}

function WaterfallCard({ item, ticket }: { item: Footprint; ticket: string | null }) {
  // 列表响应已带第一张照片的 thumb，卡片不再逐卡请求照片列表（M1 消掉的 N+1）
  const cover = item.coverThumbUrl?.trim();
  const province = item.province?.trim();
  const region = regionLabel(item);
  const transport = transportLabel(item.transportMode);
  const companions = companionsLabel(item.companions);
  const note = item.note?.trim();
  const tags = item.tags ?? [];

  return (
    <article className="fpw-card" data-testid="records-card">
      {cover ? (
        <div className="fpw-photos is-single">
          <span className="fpw-photo">
            <img
              src={footprintPhotoSrc({ url: cover }, ticket)}
              alt={`${item.placeName} 的封面照片`}
              loading="lazy"
            />
          </span>
        </div>
      ) : null}

      <div className="fpw-card-body">
        <h3 className="fpw-title">{item.placeName}</h3>
        <div className="fpw-meta">
          {province ? <span>{province}</span> : <Tag color="orange">待补省份</Tag>}
          {region ? <span>{region}</span> : null}
          <time className="fpw-date" dateTime={item.visitedAt}>
            {dayjs(item.visitedAt).format('YYYY-MM-DD HH:mm')}
          </time>
          {transport ? <span>{transport}</span> : null}
          {item.stayDays != null ? <span>停留 {item.stayDays} 天</span> : null}
          {companions ? <span>{companions}</span> : null}
          <span className={item.perCapitaCost == null ? 'fpw-cost is-missing' : 'fpw-cost'}>
            {costLabel(item.perCapitaCost)}
          </span>
        </div>
        {tags.length > 0 ? (
          <div className="fpw-tags">
            {tags.map((tag) => (
              <Tag key={tag} className="fpw-tag">
                {tag}
              </Tag>
            ))}
          </div>
        ) : null}
        {note ? <p className="fpw-note">{note}</p> : null}
      </div>
    </article>
  );
}

interface Props {
  items: Footprint[];
  loadingMore: boolean;
  hasMore: boolean;
  onLoadMore: () => void;
}

/** 瀑布流卡片墙：CSS columns 分栏，卡片 break-inside 避免被拆到两栏；封面走 media-read 票据 */
export default function FootprintWaterfall({ items, loadingMore, hasMore, onLoadMore }: Props) {
  const ticket = useAccessTicket('media-read');

  if (items.length === 0) return null;

  return (
    <>
      <div className="fpw-columns">
        {items.map((item) => (
          <WaterfallCard key={item.id} item={item} ticket={ticket} />
        ))}
      </div>
      <div className="fpw-footer">
        {hasMore ? (
          <Button loading={loadingMore} onClick={onLoadMore} data-testid="records-load-more">
            加载更多
          </Button>
        ) : (
          <span className="fpw-done">已全部加载</span>
        )}
      </div>
    </>
  );
}
