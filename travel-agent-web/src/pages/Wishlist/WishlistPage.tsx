import { useEffect, useState } from 'react';
import {
  App,
  Button,
  DatePicker,
  Form,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Segmented,
  Tag,
} from 'antd';
import {
  ArrowLeftOutlined,
  DeleteOutlined,
  EditOutlined,
  GiftOutlined,
  PlusOutlined,
} from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useNavigate } from 'react-router-dom';
import AppShell from '../../components/AppShell';
import RunStatus from '../../components/RunStatus';
import {
  archiveWishlist,
  createWishlist,
  deleteWishlist,
  fulfillWishlist,
  listWishlists,
  updateWishlist,
} from '../../api/wishlist';
import type { Wishlist } from '../../types/wishlist';
import './wishlist.css';

type Tab = 'pending' | 'fulfilled' | 'archived';

const TAB_OPTIONS: { value: Tab; label: string }[] = [
  { value: 'pending', label: '待实现' },
  { value: 'fulfilled', label: '已实现' },
  { value: 'archived', label: '已归档' },
];

const STATUS_META: Record<string, { label: string; color: string }> = {
  pending: { label: '待实现', color: 'gold' },
  fulfilled: { label: '已实现', color: 'green' },
  archived: { label: '已归档', color: 'default' },
};

interface WishFormValues {
  title: string;
  destination?: string;
  targetYear?: number | null;
  note?: string;
}

interface FulfillFormValues {
  placeName: string;
  cityName?: string;
  visitedAt: Dayjs;
  note?: string;
}

function errorText(error: unknown, fallback: string): string {
  return error instanceof Error && error.message ? error.message : fallback;
}

/**
 * 心愿单：行前记下「想去哪里」，成行后一键生成手工足迹（V40）。
 *
 * 新建/编辑只收标题、目的地、目标年份、备注；状态变化只走「生成足迹」或「归档」两个动作，
 * 不在表单里直接改状态。生成足迹的弹窗预填标题/目的地/备注，用户可改成实际到访信息。
 */
export default function WishlistPage() {
  const navigate = useNavigate();
  const { message } = App.useApp();
  const [tab, setTab] = useState<Tab>('pending');
  const [items, setItems] = useState<Wishlist[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [reloadToken, setReloadToken] = useState(0);
  const [saving, setSaving] = useState(false);

  const [editOpen, setEditOpen] = useState(false);
  const [editTarget, setEditTarget] = useState<Wishlist | null>(null);
  const [editForm] = Form.useForm<WishFormValues>();

  const [fulfillOpen, setFulfillOpen] = useState(false);
  const [fulfillTarget, setFulfillTarget] = useState<Wishlist | null>(null);
  const [fulfillForm] = Form.useForm<FulfillFormValues>();

  useEffect(() => {
    let cancelled = false;
    listWishlists(tab)
      .then((rows) => {
        if (!cancelled) setItems(rows);
      })
      .catch((failure: unknown) => {
        if (!cancelled) setError(errorText(failure, '心愿单加载失败'));
      });
    return () => {
      cancelled = true;
    };
  }, [tab, reloadToken]);

  const reload = () => {
    setItems(null);
    setError(null);
    setReloadToken((token) => token + 1);
  };

  /** 切换状态页签：先回到加载态再发请求，避免短暂展示上一个页签的数据 */
  const changeTab = (next: Tab) => {
    if (next === tab) return;
    setTab(next);
    setItems(null);
    setError(null);
  };

  const openCreate = () => {
    setEditTarget(null);
    editForm.resetFields();
    editForm.setFieldsValue({ targetYear: null });
    setEditOpen(true);
  };

  const openEdit = (wishlist: Wishlist) => {
    setEditTarget(wishlist);
    editForm.setFieldsValue({
      title: wishlist.title,
      destination: wishlist.destination ?? undefined,
      targetYear: wishlist.targetYear ?? null,
      note: wishlist.note ?? undefined,
    });
    setEditOpen(true);
  };

  const submitEdit = async () => {
    const values = await editForm.validateFields();
    setSaving(true);
    try {
      const payload = {
        title: values.title.trim(),
        destination: values.destination?.trim() || null,
        note: values.note?.trim() || null,
        targetYear: values.targetYear ?? null,
      };
      if (editTarget) {
        await updateWishlist(editTarget.id, payload);
        message.success('心愿已更新');
      } else {
        await createWishlist(payload);
        message.success('心愿已添加');
      }
      setEditOpen(false);
      reload();
    } catch (failure) {
      if (failure instanceof Error) message.error(failure.message);
    } finally {
      setSaving(false);
    }
  };

  const remove = async (wishlist: Wishlist) => {
    try {
      await deleteWishlist(wishlist.id);
      message.success('心愿已删除');
      reload();
    } catch (failure) {
      message.error(errorText(failure, '删除失败'));
    }
  };

  const archive = async (wishlist: Wishlist) => {
    try {
      await archiveWishlist(wishlist.id);
      message.success('已归档');
      reload();
    } catch (failure) {
      message.error(errorText(failure, '归档失败'));
    }
  };

  const openFulfill = (wishlist: Wishlist) => {
    setFulfillTarget(wishlist);
    fulfillForm.setFieldsValue({
      placeName: wishlist.title,
      cityName: wishlist.destination ?? undefined,
      visitedAt: dayjs(),
      note: wishlist.note ?? undefined,
    });
    setFulfillOpen(true);
  };

  const submitFulfill = async () => {
    if (!fulfillTarget) return;
    const values = await fulfillForm.validateFields();
    setSaving(true);
    try {
      await fulfillWishlist(fulfillTarget.id, {
        placeName: values.placeName.trim(),
        cityName: values.cityName?.trim() || '',
        visitedAt: values.visitedAt.format('YYYY-MM-DDTHH:mm:ss'),
        note: values.note ?? '',
      });
      setFulfillOpen(false);
      message.success('已生成足迹，可在足迹记录里查看');
      reload();
    } catch (failure) {
      message.error(errorText(failure, '生成足迹失败'));
    } finally {
      setSaving(false);
    }
  };

  let body;
  if (error) {
    body = (
      <div className="wish-state">
        <RunStatus
          status="failed"
          text="心愿单加载失败"
          detail={error}
          actions={[{ label: '重试', onClick: reload, testId: 'wishlist-retry' }]}
        />
      </div>
    );
  } else if (items === null) {
    body = (
      <div className="wish-state">
        <RunStatus status="loading" text="正在加载心愿…" />
      </div>
    );
  } else if (items.length === 0) {
    body = (
      <div className="wish-state">
        <RunStatus
          status="empty"
          text={tab === 'pending' ? '还没有想去的旅行' : '这里还没有心愿'}
          actions={
            tab === 'pending'
              ? [{ label: '记一个心愿', onClick: openCreate, testId: 'wishlist-empty-add' }]
              : undefined
          }
        />
      </div>
    );
  } else {
    body = (
      <div className="wish-list">
        {items.map((wishlist) => {
          const meta = STATUS_META[wishlist.status] ?? {
            label: wishlist.status,
            color: 'default',
          };
          return (
            <article className="wish-card" data-testid="wishlist-card" key={wishlist.id}>
              <div className="wish-card-head">
                <h3 className="wish-card-title">{wishlist.title}</h3>
                <Tag color={meta.color}>{meta.label}</Tag>
              </div>
              <div className="wish-card-meta">
                {wishlist.destination ? <span>{wishlist.destination}</span> : null}
                {wishlist.targetYear != null ? <span>{wishlist.targetYear} 年</span> : null}
                {wishlist.footprintId != null ? (
                  <span>已生成足迹 #{wishlist.footprintId}</span>
                ) : null}
              </div>
              {wishlist.note ? <p className="wish-card-note">{wishlist.note}</p> : null}
              <div className="wish-card-actions">
                {wishlist.status === 'pending' ? (
                  <>
                    <Button
                      size="small"
                      type="primary"
                      onClick={() => openFulfill(wishlist)}
                      data-testid={`wishlist-fulfill-${wishlist.id}`}
                    >
                      去过了，生成足迹
                    </Button>
                    <Button size="small" onClick={() => void archive(wishlist)}>
                      归档
                    </Button>
                  </>
                ) : null}
                <Button
                  size="small"
                  type="text"
                  icon={<EditOutlined />}
                  aria-label={`编辑 ${wishlist.title}`}
                  onClick={() => openEdit(wishlist)}
                />
                <Popconfirm
                  title="删除这个心愿？"
                  description="只删除心愿本身，已经生成的足迹不受影响。"
                  okText="删除"
                  cancelText="取消"
                  onConfirm={() => void remove(wishlist)}
                >
                  <Button
                    size="small"
                    type="text"
                    danger
                    icon={<DeleteOutlined />}
                    aria-label={`删除 ${wishlist.title}`}
                  />
                </Popconfirm>
              </div>
            </article>
          );
        })}
      </div>
    );
  }

  return (
    <AppShell active="footprint">
      <div className="wish-page" data-testid="wishlist-page">
        <header className="wish-head">
          <Button
            type="text"
            icon={<ArrowLeftOutlined />}
            aria-label="返回足迹"
            onClick={() => navigate('/footprint')}
          />
          <div className="wish-title">
            <b>
              <GiftOutlined aria-hidden="true" /> 心愿单
            </b>
            <span>想去的地方，成行后一键生成足迹</span>
          </div>
          <div className="wish-actions">
            <Segmented
              aria-label="按状态筛选心愿"
              value={tab}
              options={TAB_OPTIONS}
              onChange={(value) => changeTab(value as Tab)}
            />
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={openCreate}
              data-testid="wishlist-add"
            >
              添加心愿
            </Button>
          </div>
        </header>

        {body}
      </div>

      <Modal
        title={editTarget ? '编辑心愿' : '添加心愿'}
        open={editOpen}
        onCancel={() => setEditOpen(false)}
        onOk={() => void submitEdit()}
        confirmLoading={saving}
        okText="保存"
        cancelText="取消"
        destroyOnHidden
      >
        <Form form={editForm} layout="vertical">
          <Form.Item
            name="title"
            label="心愿"
            rules={[{ required: true, whitespace: true, message: '请填写想去的地方' }]}
          >
            <Input placeholder="例如 去冰岛看极光" maxLength={200} />
          </Form.Item>
          <div className="wish-form-row">
            <Form.Item name="destination" label="目的地" style={{ flex: 1 }}>
              <Input placeholder="例如 雷克雅未克" maxLength={100} />
            </Form.Item>
            <Form.Item name="targetYear" label="目标年份" style={{ flex: 1 }}>
              <InputNumber
                min={1900}
                max={9999}
                precision={0}
                placeholder="可后补"
                style={{ width: '100%' }}
              />
            </Form.Item>
          </div>
          <Form.Item name="note" label="备注">
            <Input.TextArea rows={3} maxLength={500} showCount placeholder="为什么想去、和谁去…" />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        title={fulfillTarget ? `生成足迹 · ${fulfillTarget.title}` : '生成足迹'}
        open={fulfillOpen}
        onCancel={() => setFulfillOpen(false)}
        onOk={() => void submitFulfill()}
        confirmLoading={saving}
        okText="生成足迹"
        cancelText="取消"
        destroyOnHidden
      >
        <Form form={fulfillForm} layout="vertical">
          <Form.Item
            name="placeName"
            label="到访地点"
            rules={[{ required: true, whitespace: true, message: '请填写到访地点' }]}
          >
            <Input placeholder="例如 蓝湖温泉" maxLength={200} />
          </Form.Item>
          <div className="wish-form-row">
            <Form.Item name="cityName" label="城市" style={{ flex: 1 }}>
              <Input placeholder="例如 格林达维克" maxLength={100} />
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
          <Form.Item name="note" label="备注">
            <Input.TextArea rows={3} maxLength={500} showCount />
          </Form.Item>
        </Form>
      </Modal>
    </AppShell>
  );
}
