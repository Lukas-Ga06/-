import { useState } from 'react';
import { App, Button, DatePicker, Drawer, Empty, Form, Input, List, Modal, Popconfirm } from 'antd';
import { CameraOutlined, DeleteOutlined, EditOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import {
  createDiary,
  deleteDiary,
  deleteDiaryPhoto,
  listDiaryPhotos,
  updateDiary,
  uploadDiaryPhoto,
} from '../../api/footprint';
import type { TravelDiary, TravelDiaryPhoto } from '../../types/footprint';
import PhotoWall from './PhotoWall';

interface Props {
  diaries: TravelDiary[];
  loading: boolean;
  ticket: string | null;
  onChanged: () => void;
}

interface DiaryFormValues {
  diaryDate: Dayjs;
  content: string;
}

/** 旅行日记：按日期记录文字与照片；与足迹解耦，足迹删除后日记仍保留 */
export default function DiaryList({ diaries, loading, ticket, onChanged }: Props) {
  const { message } = App.useApp();
  const [editing, setEditing] = useState<TravelDiary | null>(null);
  const [open, setOpen] = useState(false);
  const [saving, setSaving] = useState(false);
  const [form] = Form.useForm<DiaryFormValues>();
  const [photoTarget, setPhotoTarget] = useState<TravelDiary | null>(null);
  const [photos, setPhotos] = useState<TravelDiaryPhoto[]>([]);
  const [photosLoading, setPhotosLoading] = useState(false);
  const [uploading, setUploading] = useState(false);

  const openAdd = () => {
    setEditing(null);
    form.setFieldsValue({ diaryDate: dayjs(), content: '' });
    setOpen(true);
  };

  const openEdit = (diary: TravelDiary) => {
    setEditing(diary);
    form.setFieldsValue({ diaryDate: dayjs(diary.diaryDate), content: diary.content });
    setOpen(true);
  };

  const submit = async () => {
    const values = await form.validateFields();
    setSaving(true);
    try {
      if (editing) {
        await updateDiary(editing.id, {
          diaryDate: values.diaryDate.format('YYYY-MM-DD'),
          content: values.content.trim(),
        });
      } else {
        await createDiary({
          diaryDate: values.diaryDate.format('YYYY-MM-DD'),
          content: values.content.trim(),
        });
      }
      setOpen(false);
      message.success(editing ? '日记已更新' : '日记已保存');
      onChanged();
    } catch (error) {
      if (error instanceof Error) message.error(error.message);
    } finally {
      setSaving(false);
    }
  };

  const remove = async (id: number) => {
    try {
      await deleteDiary(id);
      message.success('已删除日记');
      onChanged();
    } catch (error) {
      message.error(error instanceof Error ? error.message : '删除失败');
    }
  };

  const openPhotos = async (diary: TravelDiary) => {
    setPhotoTarget(diary);
    setPhotosLoading(true);
    try {
      setPhotos(await listDiaryPhotos(diary.id));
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
      await uploadDiaryPhoto(photoTarget.id, file);
      setPhotos(await listDiaryPhotos(photoTarget.id));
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
      await deleteDiaryPhoto(photoId);
      if (photoTarget) setPhotos(await listDiaryPhotos(photoTarget.id));
      message.success('照片已删除');
    } catch (error) {
      message.error(error instanceof Error ? error.message : '删除失败');
    }
  };

  return (
    <div className="fp-records">
      <div className="fp-records-head">
        <span>旅行日记 · {diaries.length} 篇</span>
        <Button size="small" type="primary" icon={<PlusOutlined />} onClick={openAdd}>
          写日记
        </Button>
      </div>

      {!loading && diaries.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="还没有日记，记下这次旅行的感受" />
      ) : (
        <List
          size="small"
          loading={loading}
          dataSource={diaries}
          renderItem={(diary) => (
            <List.Item
              actions={[
                <Button
                  key="photos"
                  type="text"
                  size="small"
                  icon={<CameraOutlined />}
                  aria-label={`查看 ${diary.diaryDate} 日记的照片`}
                  onClick={() => void openPhotos(diary)}
                />,
                <Button
                  key="edit"
                  type="text"
                  size="small"
                  icon={<EditOutlined />}
                  aria-label={`编辑 ${diary.diaryDate} 日记`}
                  onClick={() => openEdit(diary)}
                />,
                <Popconfirm
                  key="delete"
                  title="删除这篇日记？"
                  description="文字与照片会一并删除，无法恢复。"
                  okText="删除"
                  cancelText="取消"
                  onConfirm={() => void remove(diary.id)}
                >
                  <Button
                    type="text"
                    danger
                    size="small"
                    icon={<DeleteOutlined />}
                    aria-label={`删除 ${diary.diaryDate} 日记`}
                  />
                </Popconfirm>,
              ]}
            >
              <List.Item.Meta
                title={dayjs(diary.diaryDate).format('YYYY 年 MM 月 DD 日')}
                description={
                  <span className="fp-diary-text">
                    {diary.content.length > 80 ? `${diary.content.slice(0, 80)}…` : diary.content}
                  </span>
                }
              />
            </List.Item>
          )}
        />
      )}

      <Modal
        title={editing ? '编辑日记' : '写日记'}
        open={open}
        onCancel={() => setOpen(false)}
        onOk={() => void submit()}
        confirmLoading={saving}
        okText="保存"
        cancelText="取消"
        destroyOnHidden
      >
        <Form form={form} layout="vertical">
          <Form.Item
            name="diaryDate"
            label="日期"
            rules={[{ required: true, message: '请选择日期' }]}
          >
            <DatePicker style={{ width: '100%' }} allowClear={false} />
          </Form.Item>
          <Form.Item
            name="content"
            label="正文"
            rules={[{ required: true, message: '写点什么吧' }]}
          >
            <Input.TextArea rows={8} maxLength={20000} showCount />
          </Form.Item>
        </Form>
      </Modal>

      <Drawer
        title={photoTarget ? `日记照片 · ${photoTarget.diaryDate}` : '日记照片'}
        open={photoTarget != null}
        onClose={() => setPhotoTarget(null)}
        width={520}
      >
        <PhotoWall
          photos={photos}
          ticket={ticket}
          uploading={uploading || photosLoading}
          onUpload={(file) => void upload(file)}
          onDelete={(id) => void removePhoto(id)}
        />
      </Drawer>
    </div>
  );
}
