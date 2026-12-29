import { Button, Input, InputNumber, Radio } from 'antd';
import type { PlanFormState } from '../planForm';
import type { PatchPlanForm } from './types';
import { duration } from '../planningInput';

const mealNames = { breakfast: '早餐', lunch: '午餐', dinner: '晚餐' } as const;

export default function RecordedRequirements({
  form,
  patch,
}: {
  form: PlanFormState;
  patch: PatchPlanForm;
}) {
  const { appointments } = form;
  function update(index: number, change: Partial<PlanFormState['appointments'][number]>) {
    patch({ appointments: appointments.map((a, i) => (i === index ? { ...a, ...change } : a)) });
  }
  return (
    <details className="plan3-sec plan3-recorded">
      <summary>房间、餐次与预约</summary>
      <p>
        房间默认按每两人一间估算，指定房数前请确认入住条件。默认每天安排午餐和晚餐。固定预约会优先保留，未核价的大交通单独提示。
      </p>
      <div className="plan3-chips">
        <label>
          房间{' '}
          <InputNumber
            aria-label="房间数"
            min={1}
            max={20}
            value={form.rooms}
            placeholder="未指定"
            onChange={(v) => patch({ rooms: v })}
          />
        </label>
        {(['breakfast', 'lunch', 'dinner'] as const).map((k) => (
          <label key={k}>
            {mealNames[k]}{' '}
            <InputNumber
              aria-label={mealNames[k] + '次数'}
              min={0}
              max={duration(form)}
              placeholder="未指定"
              value={form.meals[k]}
              onChange={(v) => patch({ meals: { ...form.meals, [k]: v } })}
            />
          </label>
        ))}
      </div>
      <div className="plan3-chips">
        <span>预算范围</span>
        <Radio.Group
          value={form.includeIntercity}
          onChange={(e) => patch({ includeIntercity: e.target.value })}
        >
          <Radio value={null}>未指定</Radio>
          <Radio value={true}>含大交通</Radio>
          <Radio value={false}>不含大交通</Radio>
        </Radio.Group>
      </div>
      {appointments.map((a, i) => (
        <div key={i} className="plan3-chips" role="group" aria-label={'预约 ' + (i + 1)}>
          <Input
            aria-label="预约名称"
            placeholder="预约名称"
            maxLength={100}
            value={a.title}
            onChange={(e) => update(i, { title: e.target.value })}
          />
          <label>
            第{' '}
            <InputNumber
              aria-label="预约日序"
              min={1}
              max={duration(form)}
              value={a.day}
              onChange={(v) => update(i, { day: v ?? 1 })}
            />{' '}
            天
          </label>
          <label>
            开始{' '}
            <input
              type="time"
              value={a.start}
              onChange={(e) => update(i, { start: e.target.value })}
            />
          </label>
          <label>
            结束{' '}
            <input type="time" value={a.end} onChange={(e) => update(i, { end: e.target.value })} />
          </label>
          <Button
            type="text"
            onClick={() => patch({ appointments: appointments.filter((_, j) => i !== j) })}
          >
            移除预约
          </Button>
        </div>
      ))}
      <Button
        disabled={appointments.length >= 30}
        onClick={() =>
          patch({
            appointments: [...appointments, { day: 1, title: '', start: '10:00', end: '11:00' }],
          })
        }
      >
        添加固定预约
      </Button>
    </details>
  );
}
