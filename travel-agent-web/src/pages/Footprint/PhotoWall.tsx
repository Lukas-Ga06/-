import { Button, Empty, Popconfirm, Upload } from 'antd';
import { DeleteOutlined, UploadOutlined } from '@ant-design/icons';
import { footprintPhotoSrc } from '../../api/footprint';
import type { FootprintPhoto, TravelDiaryPhoto } from '../../types/footprint';

interface Props {
  photos: (FootprintPhoto | TravelDiaryPhoto)[];
  ticket: string | null;
  uploading: boolean;
  onUpload: (file: File) => void;
  onDelete: (id: number) => void;
}

/**
 * 足迹/日记照片墙：与行程照片共用 media-read 票据鉴权。
 * 只做展示与上传/删除；归属校验在服务端，前端不按 owner 过滤。
 */
export default function PhotoWall({ photos, ticket, uploading, onUpload, onDelete }: Props) {
  return (
    <div className="fpw-wrap">
      <div className="fpw-actions">
        <Upload
          accept="image/*"
          showUploadList={false}
          beforeUpload={(file) => {
            onUpload(file);
            // 交给父级走 API：不走 antd 自己的上传通道
            return false;
          }}
        >
          <Button size="small" icon={<UploadOutlined />} loading={uploading}>
            上传照片
          </Button>
        </Upload>
        <span className="fpw-hint">jpg/png/webp，单张 ≤10MB</span>
      </div>
      {photos.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="还没有照片" />
      ) : (
        <div className="fpw-grid">
          {photos.map((photo) => (
            <div className="fpw-item" key={photo.id}>
              <img
                src={ticket ? footprintPhotoSrc(photo, ticket) : photo.url}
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
          ))}
        </div>
      )}
    </div>
  );
}
