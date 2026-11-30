import { useState } from 'react';
import {
  App,
  Button,
  DatePicker,
  Drawer,
  Empty,
  Form,
  Input,
  InputNumber,
  List,
  Modal,
  Popconfirm,
  Tag,
} from 'antd';
import { CameraOutlined, DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import {
  createFootprint,
  deleteFootprint,
  deleteFootprintPhoto,
  listFootprintPhotos,
  uploadFootprintPhoto,
} from '../../api/footprint';
import type { Footprint, FootprintPhoto } from '../../types/footprint';
import PhotoWall from './PhotoWall';

interface Props {
  footprints: Footprint[];
  loading: boolean;
  ticket: string | null;
  onChanged: () => void;
}

interface FootprintFormValues {
  placeName: string;
  cityName?: string;
  visitedAt: Dayjs;
  note?: string;
  latitude?: number | null;
  longitude?: number | null;
}

/** 足迹记录：手工新增/删除 + 每个足迹的照片墙；自动足迹标注来源，删除后可在行程页重新打卡恢复 */
export default function FootprintRecords({ footprints, loading, ticket, onChanged }: Props) {
  const { message } = App.useApp();
  const [addOpen, setAddOpen] = useState(false);
  const [saving, setSaving] = useState(false);
  const [form] = Form.useForm<FootprintFormValues>();
  const [photoTarget, setPhotoTarget] = useState<Footprint | null>(null);
  const [photos, setPhotos] = useState<FootprintPhoto[]>([]);
  const [photosLoading, setPhotosLoading] = useState(false);
  const [uploading, setUploading] = useState(false);

  const openAdd = () => {
    form.setFieldsValue({ visitedAt: dayjs(), placeName: '', cityName: '', note: '' });
    setAddOpen(true);
  };

  const submit = async () => {
    const values = await form.validateFields();
    setSaving(true);
    try {
      await createFootprint({
        placeName: values.placeName.trim(),
        cityName: values.cityName?.trim() || null,
        visitedAt: values.visitedAt.format('YYYY-MM-DDTHH:mm:ss'),
        note: values.note?.trim() || null,
        latitude: values.latitude ?? null,
        longitude: values.longitude ?? null,
      });
      setAddOpen(false);
      message.success('已添加足迹');
      onChanged();
    } catch (error) {
      if (error instanceof Error) message.error(error.message);
    } finally {
      setSaving(false);
    }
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
        <Button size="small" type="primary" icon={<PlusOutlined />} onClick={openAdd}>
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
          renderItem={(item) => (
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
                  </span>
                }
                description={`${item.cityName ? `${item.cityName} · ` : ''}${dayjs(item.visitedAt).format('YYYY-MM-DD HH:mm')}${item.note ? ` · ${item.note}` : ''}`}
              />
            </List.Item>
          )}
        />
      )}

      <Modal
        title="添加足迹"
        open={addOpen}
        onCancel={() => setAddOpen(false)}
        onOk={() => void submit()}
        confirmLoading={saving}
        okText="保存"
        cancelText="取消"
        destroyOnHidden
      >
        <Form form={form} layout="vertical">
          <Form.Item
            name="placeName"
            label="地点"
            rules={[{ required: true, message: '请填写到访地点' }]}
          >
            <Input placeholder="例如 西湖" maxLength={200} />
          </Form.Item>
          <div style={{ display: 'flex', gap: 8 }}>
            <Form.Item name="cityName" label="城市" style={{ flex: 1 }}>
              <Input placeholder="例如 杭州" maxLength={100} />
            </Form.Item>
            <Form.Item
              name="visitedAt"
              label="到访时间"
              style={{ flex: 1 }}
              rules={[{ required: true }]}
            >
              <DatePicker showTime style={{ width: '100%' }} allowClear={false} />
            </Form.Item>
          </div>
          <div style={{ display: 'flex', gap: 8 }}>
            <Form.Item name="latitude" label="纬度（可选）" style={{ flex: 1 }}>
              <InputNumber min={-90} max={90} step={0.000001} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="longitude" label="经度（可选）" style={{ flex: 1 }}>
              <InputNumber min={-180} max={180} step={0.000001} style={{ width: '100%' }} />
            </Form.Item>
          </div>
          <Form.Item name="note" label="备注">
            <Input.TextArea rows={2} maxLength={500} showCount />
          </Form.Item>
        </Form>
      </Modal>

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
