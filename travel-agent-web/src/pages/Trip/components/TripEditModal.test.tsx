// @vitest-environment happy-dom
import { useState } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import TripEditModal from './TripEditModal';
import type { Trip } from '../../../types/trip';

const baseTrip: Trip = {
  id: 1,
  name: '杭州行',
  destination: '杭州',
  origin: '上海',
  startDate: '2026-12-10',
  endDate: '2026-12-12',
  budget: 3000,
  status: 'PLANNING',
  createdAt: '2026-12-01',
};

interface HarnessProps {
  trip: Trip | null;
  onSave: (values: { name: string; destination: string; origin: string }) => void;
}

/** 用真实 state 控制开关：验证「打开回填 → 编辑 → 保存」的完整行为 */
function Harness({ trip, onSave }: HarnessProps) {
  const [open, setOpen] = useState(true);
  return (
    <TripEditModal
      open={open}
      trip={trip}
      saving={false}
      onSave={(values) => {
        onSave(values);
        setOpen(false);
      }}
      onCancel={() => setOpen(false)}
    />
  );
}

afterEach(() => {
  cleanup();
});

describe('TripEditModal · 编辑行程', () => {
  it('打开时回填名称/目的地/出发地，保存回调带 trim 后的值', async () => {
    const onSave = vi.fn();
    render(<Harness trip={baseTrip} onSave={onSave} />);

    expect((screen.getByLabelText('行程名称') as HTMLInputElement).value).toBe('杭州行');
    expect((screen.getByLabelText('目的地') as HTMLInputElement).value).toBe('杭州');
    expect((screen.getByLabelText('出发地') as HTMLInputElement).value).toBe('上海');

    fireEvent.change(screen.getByLabelText('行程名称'), { target: { value: ' 杭州周末游 ' } });
    fireEvent.change(screen.getByLabelText('出发地'), { target: { value: ' 苏州' } });
    fireEvent.click(screen.getByText('保 存'));

    await waitFor(() =>
      expect(onSave).toHaveBeenCalledWith({
        name: '杭州周末游',
        destination: '杭州',
        origin: '苏州',
      }),
    );
  });

  it('清空出发地后保存：origin 以空串提交（后端约定空串=清空）', async () => {
    const onSave = vi.fn();
    render(<Harness trip={baseTrip} onSave={onSave} />);

    fireEvent.change(screen.getByLabelText('出发地'), { target: { value: '' } });
    fireEvent.click(screen.getByText('保 存'));

    await waitFor(() =>
      expect(onSave).toHaveBeenCalledWith({ name: '杭州行', destination: '杭州', origin: '' }),
    );
  });

  it('名称/目的地为空时校验拦截，不触发保存', async () => {
    const onSave = vi.fn();
    render(<Harness trip={{ ...baseTrip, origin: undefined }} onSave={onSave} />);

    fireEvent.change(screen.getByLabelText('目的地'), { target: { value: '' } });
    fireEvent.click(screen.getByText('保 存'));

    await waitFor(() => expect(screen.getByText('请填写目的地')).toBeTruthy());
    expect(onSave).not.toHaveBeenCalled();
  });
});
