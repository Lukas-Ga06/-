import { useEffect, useState } from 'react';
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
  Select,
  Tag,
} from 'antd';
import { CameraOutlined, DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import {
  createFootprint,
  deleteFootprint,
  deleteFootprintPhoto,
  listFootprintPhotos,
  listTags,
  uploadFootprintPhoto,
} from '../../api/footprint';
import { TRANSPORT_MODES } from '../../types/footprint';
import type {
  Footprint,
  FootprintPhoto,
  TagSuggestion,
  TransportMode,
} from '../../types/footprint';
import PhotoWall from './PhotoWall';
import { PROVINCES } from './provinces';

const PROVINCE_OPTIONS = PROVINCES.map((name) => ({ value: name, label: name }));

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

interface FootprintFormValues {
  placeName: string;
  cityName?: string;
  visitedAt: Dayjs;
  note?: string;
  latitude?: number | null;
  longitude?: number | null;
  province?: string;
  district?: string;
  stayDays?: number | null;
  companions?: number | null;
  transportMode?: TransportMode;
  perCapitaCost?: number | null;
  tags?: string[];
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
  const [tagOptions, setTagOptions] = useState<TagSuggestion[]>([]);

  useEffect(() => {
    let cancelled = false;
    listTags()
      .then((rows) => {
        if (!cancelled) setTagOptions(rows);
      })
      .catch(() => {
        // 联想失败不阻断手工输入：antd 的 tags 模式仍可自由填
        console.warn('[footprint] 标签联想加载失败，添加足迹时暂不展示候选');
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const openAdd = () => {
    form.resetFields();
    form.setFieldsValue({
      visitedAt: dayjs(),
      placeName: '',
      cityName: '',
      note: '',
      province: undefined,
      district: undefined,
      stayDays: null,
      companions: null,
      transportMode: undefined,
      perCapitaCost: null,
      tags: [],
    });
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
        province: values.province?.trim() || null,
        district: values.district?.trim() || null,
        stayDays: values.stayDays ?? null,
        companions: values.companions ?? null,
        transportMode: values.transportMode ?? null,
        perCapitaCost: values.perCapitaCost ?? null,
        tags: values.tags ?? [],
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
          <div className="fp-form-row">
            <Form.Item name="province" label="省份">
              <Select
                allowClear
                showSearch
                optionFilterProp="label"
                options={PROVINCE_OPTIONS}
                placeholder="未选可后补"
              />
            </Form.Item>
            <Form.Item name="district" label="区县">
              <Input placeholder="例如 西湖区" maxLength={100} />
            </Form.Item>
          </div>
          <div className="fp-form-row">
            <Form.Item name="stayDays" label="停留天数">
              <InputNumber min={1} precision={0} placeholder="例如 3" />
            </Form.Item>
            <Form.Item name="companions" label="同行人数">
              <InputNumber min={0} precision={0} placeholder="0=独自" />
            </Form.Item>
            <Form.Item name="transportMode" label="交通方式">
              <Select allowClear options={TRANSPORT_MODES} placeholder="未选可后补" />
            </Form.Item>
          </div>
          <div className="fp-form-row">
            <Form.Item name="perCapitaCost" label="人均花费（元）">
              <InputNumber min={0} precision={2} step={10} placeholder="例如 800" />
            </Form.Item>
          </div>
          <Form.Item name="tags" label="标签">
            <Select
              mode="tags"
              maxCount={10}
              tokenSeparators={[',', '，']}
              placeholder="例如 蜜月、带娃、出差顺路（最多 10 个）"
              options={tagOptions.map((tag) => ({ value: tag.name, label: tag.name }))}
            />
          </Form.Item>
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
