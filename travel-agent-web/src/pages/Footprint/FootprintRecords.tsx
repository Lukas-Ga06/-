import { useState } from 'react';
import { App, Button, Drawer, Empty, List, Popconfirm, Tag } from 'antd';
import { CameraOutlined, DeleteOutlined, EditOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs from 'dayjs';
import {
  deleteFootprint,
  deleteFootprintPhoto,
  listFootprintPhotos,
  uploadFootprintPhoto,
} from '../../api/footprint';
import { TRANSPORT_MODES } from '../../types/footprint';
import type { Footprint, FootprintPhoto } from '../../types/footprint';
import FootprintFormModal from './FootprintFormModal';
import PhotoWall from './PhotoWall';

/** 交通方式枚举 → 中文标签；后端出现名单外的值时原样展示，不隐藏数据 */
function transportLabel(mode: Footprint['transportMode']): string | null {
  if (!mode) return null;
  return TRANSPORT_MODES.find((item) => item.value === mode)?.label ?? mode;
}

/** 人均花费展示；没记录时明确写「未记花费」，不按 0 冒充 */
function perCapitaLabel(value: number | null | undefined): string {
  if (value == null) return '未记花费';
  return `¥${Number(value).toLocaleString('zh-CN', { maximumFractionDigits: 2 })}/人`;
}

interface Props {
  footprints: Footprint[];
  loading: boolean;
  ticket: string | null;
  onChanged: () => void;
}

/** 一个弹窗承载新增与编辑：null 表示关闭，避免两份表单状态各说各话 */
type FormTarget = { mode: 'create' } | { mode: 'edit'; item: Footprint };

/** 足迹记录：手工新增/编辑/删除 + 每个足迹的照片墙；自动足迹标注来源，删除后可在行程页重新打卡恢复 */
export default function FootprintRecords({ footprints, loading, ticket, onChanged }: Props) {
  const { message } = App.useApp();
  const [formTarget, setFormTarget] = useState<FormTarget | null>(null);
  const [photoTarget, setPhotoTarget] = useState<Footprint | null>(null);
  const [photos, setPhotos] = useState<FootprintPhoto[]>([]);
  const [photosLoading, setPhotosLoading] = useState(false);
  const [uploading, setUploading] = useState(false);

  const closeForm = () => setFormTarget(null);

  const afterSaved = () => {
    setFormTarget(null);
    onChanged();
  };

  const remove = async (id: number) => {
    try {
      await deleteFootprint(id);
      message.success('已删除足迹');
      onChanged();
    } catch (error) {
      message.error(error instanceof Error ? error.message : '删除失败');
    }
  };

  const openPhotos = async (footprint: Footprint) => {
    setPhotoTarget(footprint);
    setPhotosLoading(true);
    try {
      setPhotos(await listFootprintPhotos(footprint.id));
    } catch (error) {
      message.error(error instanceof Error ? error.message : '照片加载失败');
      setPhotos([]);
    } finally {
      setPhotosLoading(false);
    }
  };

  const upload = async (file: File) => {
    if (!photoTarget) return;
    setUploading(true);
    try {
      await uploadFootprintPhoto(photoTarget.id, file);
      setPhotos(await listFootprintPhotos(photoTarget.id));
      onChanged();
      message.success('照片已上传');
    } catch (error) {
      message.error(error instanceof Error ? error.message : '上传失败');
    } finally {
      setUploading(false);
    }
  };

  const removePhoto = async (photoId: number) => {
    try {
      await deleteFootprintPhoto(photoId);
      if (photoTarget) setPhotos(await listFootprintPhotos(photoTarget.id));
      message.success('照片已删除');
    } catch (error) {
      message.error(error instanceof Error ? error.message : '删除失败');
    }
  };

  return (
    <div className="fp-records">
      <div className="fp-records-head">
        <span>足迹记录 · {footprints.length} 条</span>
        <Button
          size="small"
          type="primary"
          icon={<PlusOutlined />}
          onClick={() => setFormTarget({ mode: 'create' })}
        >
          添加足迹
        </Button>
      </div>

      {!loading && footprints.length === 0 ? (
        <Empty
          image={Empty.PRESENTED_IMAGE_SIMPLE}
          description="还没有足迹；手工记录一次到访，或在行程里完成一项安排"
        />
      ) : (
        <List
          size="small"
          loading={loading}
          dataSource={footprints}
          renderItem={(item) => {
            const province = item.province?.trim() || null;
            const region = [province, item.district?.trim()]
              .filter((part): part is string => Boolean(part))
              .join(' · ');
            const transport = transportLabel(item.transportMode);
            return (
              <List.Item
                actions={[
                  <Button
                    key="photos"
                    type="text"
                    size="small"
                    icon={<CameraOutlined />}
                    aria-label={`查看 ${item.placeName} 的照片`}
                    onClick={() => void openPhotos(item)}
                  />,
                  <Button
                    key="edit"
                    type="text"
                    size="small"
                    icon={<EditOutlined />}
                    aria-label={`编辑 ${item.placeName}`}
                    onClick={() => setFormTarget({ mode: 'edit', item })}
                  />,
                  <Popconfirm
                    key="delete"
                    title="删除这条足迹？"
                    description={
                      item.source === 'itinerary'
                        ? '自动足迹删除后，重新把行程项标为完成会再次生成。'
                        : '手工足迹删除后无法恢复。'
                    }
                    okText="删除"
                    cancelText="取消"
                    onConfirm={() => void remove(item.id)}
                  >
                    <Button
                      type="text"
                      danger
                      size="small"
                      icon={<DeleteOutlined />}
                      aria-label={`删除 ${item.placeName}`}
                    />
                  </Popconfirm>,
                ]}
              >
                <List.Item.Meta
                  title={
                    <span className="fp-record-title">
                      {item.placeName}
                      <Tag color={item.source === 'itinerary' ? 'blue' : 'green'}>
                        {item.source === 'itinerary' ? '自动' : '手工'}
                      </Tag>
                      {!province && <Tag color="orange">待补省份</Tag>}
                    </span>
                  }
                  description={
                    <div className="fp-record-desc">
                      <div className="fp-record-when">
                        {`${item.cityName ? `${item.cityName} · ` : ''}${dayjs(item.visitedAt).format('YYYY-MM-DD HH:mm')}${item.note ? ` · ${item.note}` : ''}`}
                      </div>
                      <div className="fp-record-meta">
                        {region ? <span className="fp-record-region">{region}</span> : null}
                        {item.stayDays != null ? <span>停留 {item.stayDays} 天</span> : null}
                        {item.companions != null ? (
                          <span>
                            {item.companions === 0 ? '独自' : `同行 ${item.companions} 人`}
                          </span>
                        ) : null}
                        {transport ? <Tag className="fp-record-transport">{transport}</Tag> : null}
                        <span className="fp-record-cost">{perCapitaLabel(item.perCapitaCost)}</span>
                        {(item.tags ?? []).map((tag) => (
                          <Tag key={tag} className="fp-record-tag">
                            {tag}
                          </Tag>
                        ))}
                      </div>
                    </div>
                  }
                />
              </List.Item>
            );
          }}
        />
      )}

      <FootprintFormModal
        open={formTarget !== null}
        mode={formTarget?.mode ?? 'create'}
        footprint={formTarget?.mode === 'edit' ? formTarget.item : null}
        onClose={closeForm}
        onSaved={afterSaved}
      />

      <Drawer
        title={photoTarget ? `照片 · ${photoTarget.placeName}` : '照片'}
        open={photoTarget != null}
        onClose={() => setPhotoTarget(null)}
        width={520}
      >
        <PhotoWall
          photos={photos}
          ticket={ticket}
          uploading={uploading || photosLoading}
          maxCount={9}
          onUpload={(file) => void upload(file)}
          onDelete={(id) => void removePhoto(id)}
        />
      </Drawer>
    </div>
  );
}
