import { useEffect } from 'react';
import { Form, Input, Modal } from 'antd';
import type { Trip } from '../../../types/trip';

export interface TripEditValues {
  name: string;
  destination: string;
  /** 空串原样提交：后端约定 PUT origin 空串 = 清空出发地 */
  origin: string;
}

interface Props {
  open: boolean;
  trip: Trip | null;
  saving: boolean;
  onSave: (values: TripEditValues) => void;
  onCancel: () => void;
}

/**
 * 编辑行程弹窗：名称 / 目的地 / 出发地。
 * 只改行程元数据，不碰行程条目；保存后的刷新（syncTrip + 列表缓存）由页面负责。
 */
export default function TripEditModal({ open, trip, saving, onSave, onCancel }: Props) {
  const [form] = Form.useForm<TripEditValues>();

  useEffect(() => {
    if (open && trip) {
      form.setFieldsValue({
        name: trip.name ?? '',
        destination: trip.destination ?? '',
        origin: trip.origin ?? '',
      });
    }
  }, [open, trip, form]);

  const handleOk = () => {
    void form
      .validateFields()
      .then((values) => {
        onSave({
          name: values.name.trim(),
          destination: values.destination.trim(),
          origin: values.origin?.trim() ?? '',
        });
      })
      .catch(() => undefined);
  };

  return (
    <Modal
      title="编辑行程"
      open={open}
      onCancel={onCancel}
      onOk={handleOk}
      confirmLoading={saving}
      okText="保存"
      cancelText="取消"
      destroyOnHidden
    >
      <Form form={form} layout="vertical">
        <Form.Item
          name="name"
          label="行程名称"
          rules={[{ required: true, whitespace: true, message: '请填写行程名称' }]}
        >
          <Input maxLength={200} placeholder="例如：杭州周末游" />
        </Form.Item>
        <Form.Item
          name="destination"
          label="目的地"
          rules={[{ required: true, whitespace: true, message: '请填写目的地' }]}
        >
          <Input maxLength={200} placeholder="目的地城市或地区" />
        </Form.Item>
        <Form.Item name="origin" label="出发地" extra="留空表示不设置；清空后保存即删除出发地">
          <Input maxLength={200} placeholder="出发地，可不填，例如：上海" allowClear />
        </Form.Item>
      </Form>
    </Modal>
  );
}
