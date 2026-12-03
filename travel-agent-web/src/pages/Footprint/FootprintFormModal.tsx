import { useEffect, useRef, useState } from 'react';
import { App, DatePicker, Form, Input, InputNumber, Modal, Select } from 'antd';
import type { GetRef } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { createFootprint, listTags, updateFootprint } from '../../api/footprint';
import { TRANSPORT_MODES } from '../../types/footprint';
import type {
  Footprint,
  FootprintPayload,
  TagSuggestion,
  TransportMode,
} from '../../types/footprint';
import { PROVINCES } from './provinces';
import './footprintForm.css';

const PROVINCE_OPTIONS = PROVINCES.map((name) => ({ value: name, label: name }));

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
  transportMode?: TransportMode | '';
  perCapitaCost?: number | null;
  tags?: string[];
}

export interface FootprintFormModalProps {
  open: boolean;
  mode: 'create' | 'edit';
  footprint?: Footprint | null;
  /** 从「待补省份」入口打开时，打开后直接聚焦省份选择框 */
  initialFocus?: 'province';
  onClose: () => void;
  onSaved: () => void;
}

function createDefaults(): Partial<FootprintFormValues> {
  return {
    placeName: '',
    cityName: '',
    visitedAt: dayjs(),
    note: '',
    province: undefined,
    district: '',
    stayDays: null,
    companions: null,
    transportMode: undefined,
    perCapitaCost: null,
    tags: [],
  };
}

/** 后端可能返回名单外的交通方式；列表里选不到时按未填处理，不把脏值写回 */
function transportOf(item: Footprint): TransportMode | undefined {
  const value = item.transportMode;
  if (!value) return undefined;
  return TRANSPORT_MODES.find((option) => option.value === value)?.value;
}

function editValues(item: Footprint): Partial<FootprintFormValues> {
  return {
    placeName: item.placeName,
    cityName: item.cityName ?? '',
    visitedAt: dayjs(item.visitedAt),
    note: item.note ?? '',
    latitude: item.latitude ?? null,
    longitude: item.longitude ?? null,
    province: item.province ?? undefined,
    district: item.district ?? '',
    stayDays: item.stayDays ?? null,
    companions: item.companions ?? null,
    transportMode: transportOf(item),
    perCapitaCost: item.perCapitaCost ?? null,
    tags: item.tags ?? [],
  };
}

function createPayload(values: FootprintFormValues): FootprintPayload {
  return {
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
  };
}

/**
 * 修改提交全部可编辑字段：null = 保持原值，字符串空串 = 清空。
 * 数值字段无法用 null 表达「清空」（后端把 null 当作不改），因此保持原值。
 */
function updatePayload(values: FootprintFormValues): Partial<FootprintPayload> {
  return {
    placeName: values.placeName.trim(),
    cityName: values.cityName?.trim() ?? '',
    visitedAt: values.visitedAt.format('YYYY-MM-DDTHH:mm:ss'),
    note: values.note?.trim() ?? '',
    latitude: values.latitude ?? null,
    longitude: values.longitude ?? null,
    province: values.province?.trim() ?? '',
    district: values.district?.trim() ?? '',
    stayDays: values.stayDays ?? null,
    companions: values.companions ?? null,
    transportMode: values.transportMode ?? '',
    perCapitaCost: values.perCapitaCost ?? null,
    tags: values.tags ?? [],
  };
}

/** 新增/编辑足迹的共享弹窗：字段与新增表单一致，编辑时提交全部可编辑字段以支持清空 */
export default function FootprintFormModal({
  open,
  mode,
  footprint,
  initialFocus,
  onClose,
  onSaved,
}: FootprintFormModalProps) {
  const { message } = App.useApp();
  const [form] = Form.useForm<FootprintFormValues>();
  const provinceRef = useRef<GetRef<typeof Select>>(null);
  const [saving, setSaving] = useState(false);
  const [tagOptions, setTagOptions] = useState<TagSuggestion[]>([]);
  const tagRequested = useRef(false);

  useEffect(() => {
    if (!open || tagRequested.current) return;
    tagRequested.current = true;
    let cancelled = false;
    listTags()
      .then((rows) => {
        if (cancelled) {
          tagRequested.current = false;
          return;
        }
        setTagOptions(rows);
      })
      .catch(() => {
        // 联想失败不阻断手工输入：antd 的 tags 模式仍可自由填
        tagRequested.current = false;
        console.warn('[footprint] 标签联想加载失败，弹窗内暂不展示候选');
      });
    return () => {
      cancelled = true;
    };
  }, [open]);

  useEffect(() => {
    if (!open) return;
    if (mode === 'edit' && footprint) {
      form.setFieldsValue(editValues(footprint));
      return;
    }
    form.resetFields();
    form.setFieldsValue(createDefaults());
  }, [open, mode, footprint, form]);

  useEffect(() => {
    if (!open || initialFocus !== 'province') return;
    // 等弹窗完成挂载与自身聚焦后再把焦点交给省份选择框
    const timer = window.setTimeout(() => provinceRef.current?.focus(), 0);
    return () => window.clearTimeout(timer);
  }, [open, initialFocus]);

  const submit = async () => {
    const values = await form.validateFields().catch(() => null);
    if (!values) return;
    setSaving(true);
    try {
      if (mode === 'edit' && footprint) {
        await updateFootprint(footprint.id, updatePayload(values));
      } else {
        await createFootprint(createPayload(values));
      }
      message.success(mode === 'edit' ? '已更新足迹' : '已添加足迹');
      onSaved();
    } catch (error) {
      if (error instanceof Error) message.error(error.message);
    } finally {
      setSaving(false);
    }
  };

  return (
    <Modal
      title={mode === 'edit' ? '编辑足迹' : '添加足迹'}
      open={open}
      onCancel={onClose}
      onOk={() => void submit()}
      confirmLoading={saving}
      okText="保存"
      cancelText="取消"
      okButtonProps={{ 'data-testid': 'footprint-form-submit' }}
      // 字段多于一屏：只滚表单区，保存/取消始终可见
      styles={{ body: { maxHeight: '64vh', overflowY: 'auto', paddingRight: 4 } }}
      destroyOnHidden
    >
      <div data-testid="footprint-form-modal">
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
          <div className="fpf-row">
            <Form.Item name="province" label="省份">
              <Select
                ref={provinceRef}
                data-testid="footprint-form-province"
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
          <div className="fpf-row">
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
          <div className="fpf-row">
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
      </div>
    </Modal>
  );
}
