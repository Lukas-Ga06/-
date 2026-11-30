import { Button, Empty, Popconfirm, Upload } from 'antd';
import { DeleteOutlined, UploadOutlined } from '@ant-design/icons';
import { footprintPhotoSrc } from '../../api/footprint';
import type { FootprintPhoto, TravelDiaryPhoto } from '../../types/footprint';

interface Props {
  photos: (FootprintPhoto | TravelDiaryPhoto)[];
  ticket: string | null;
  uploading: boolean;
  /** 照片张数上限（足迹 9 张）；不传表示不限制（日记照片墙） */
  maxCount?: number;
  onUpload: (file: File) => void;
  onDelete: (id: number) => void;
}

/**
 * 足迹/日记照片墙：与行程照片共用 media-read 票据鉴权。
 * 只做展示与上传/删除；归属校验在服务端，前端不按 owner 过滤。
 * 张数上限只在前端拦住「点上传」，真正的拒绝仍在服务端（第 10 张会被 400 拒绝）。
 */
export default function PhotoWall({
  photos,
  ticket,
  uploading,
  maxCount,
  onUpload,
  onDelete,
}: Props) {
  const full = maxCount != null && photos.length >= maxCount;
  return (
    <div className="fpw-wrap">
      <div className="fpw-actions">
        <Upload
          accept="image/*"
          showUploadList={false}
          maxCount={maxCount}
          disabled={full}
          beforeUpload={(file) => {
            if (full) return Upload.LIST_IGNORE;
            onUpload(file);
            // 交给父级走 API：不走 antd 自己的上传通道
            return false;
          }}
        >
          <Button size="small" icon={<UploadOutlined />} loading={uploading} disabled={full}>
            上传照片
          </Button>
        </Upload>
        <span className="fpw-hint">
          {full
            ? `已达上限（${maxCount} 张），删掉一张才能继续上传`
            : `jpg/png/webp，单张 ≤10MB${maxCount != null ? `，最多 ${maxCount} 张` : ''}`}
        </span>
      </div>
      {photos.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="还没有照片" />
      ) : (
        <div className="fpw-grid">
          {photos.map((photo) => {
            // 足迹照片有缩略图地址，日记照片没有；有就用缩略图省流量
            const source = 'thumbUrl' in photo && photo.thumbUrl ? photo.thumbUrl : photo.url;
            return (
              <div className="fpw-item" key={photo.id}>
                <img
                  src={ticket ? footprintPhotoSrc({ url: source }, ticket) : source}
                  alt={photo.originalName || '足迹照片'}
                  loading="lazy"
                />
                <Popconfirm
                  title="删除这张照片？"
                  okText="删除"
                  cancelText="取消"
                  onConfirm={() => onDelete(photo.id)}
                >
                  <Button
                    type="text"
                    danger
                    size="small"
                    className="fpw-delete"
                    icon={<DeleteOutlined />}
                    aria-label={`删除照片 ${photo.originalName || photo.id}`}
                  />
                </Popconfirm>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
