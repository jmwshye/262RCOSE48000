import { describe, expect, it } from 'vitest';
import { monthlyFrom, shiftMonth, summarize, workCsv, type WorkShift } from './reports';
import { demoIncidents, demoMonthly } from './data/demoReports';

const s = (over: Partial<WorkShift>): WorkShift => ({
  id: Math.random().toString(), userId: 'a', name: '가', workDate: '2026-12-01', checkedInAt: '2026-11-30T22:00:00Z', checkedOutAt: '2026-12-01T08:00:00Z',
  occupation: '설비', zone: '101동', expectedWage: 200000, locationStatus: 'inside', safetyCheckAt: '2026-11-30T22:05:00Z', workedMinutes: 540,
  mutuallyChecked: true, photoConfirmed: true, ...over,
});

describe('근로 집계', () => {
  it('퇴근 미기록과 일당 미입력은 합계에서 빼고 따로 센다', () => {
    const r = summarize([s({}), s({ checkedOutAt: null, workedMinutes: null }), s({ expectedWage: null, mutuallyChecked: true, photoConfirmed: false })]);
    expect(r.workerDays).toBe(3);
    expect(r.workedMinutes).toBe(1080);
    expect(r.incompleteShifts).toBe(1);
    expect(r.expectedWageTotal).toBe(400000);
    expect(r.missingWages).toBe(1);
    expect(r.statementOnlyChecks).toBe(1);
  });
  it('일당을 아무도 안 적었으면 0이 아니라 미입력', () => {
    expect(summarize([s({ expectedWage: null })]).expectedWageTotal).toBeNull();
  });
  it('작업자별로 묶고 빠진 것을 알린다', () => {
    const m = monthlyFrom('2026-12', [s({}), s({ userId: 'b', name: '나', checkedOutAt: null, workedMinutes: null })]);
    expect(m.workers.map((w) => w.name)).toEqual(['가', '나']);
    expect(m.dataGaps[0]).toContain('퇴근 미기록');
  });
  it('CSV는 BOM과 실지급 아님 표시를 넣는다', () => {
    const csv = workCsv(monthlyFrom('2026-12', [s({ zone: '101동, 3층' })]));
    expect(csv.charCodeAt(0)).toBe(0xfeff);
    expect(csv).toContain('실지급 아님');
    expect(csv).toContain('"101동, 3층"');
  });
  it('달을 넘긴다', () => {
    expect(shiftMonth('2026-01', -1)).toBe('2025-12');
    expect(shiftMonth('2026-12', 1)).toBe('2027-01');
  });
});

describe('시연 보고서', () => {
  const now = Date.parse('2026-12-20T03:00:00Z');
  it('새로고침해도 같은 값', () => {
    expect(demoMonthly('2026-12', now).summary).toEqual(demoMonthly('2026-12', now).summary);
  });
  it('일요일과 미래 날짜에는 출근이 없다', () => {
    const m = demoMonthly('2026-12', now);
    expect(m.shifts.some((x) => x.workDate === '2026-12-06')).toBe(false); // 일요일
    expect(m.shifts.some((x) => x.workDate > '2026-12-20')).toBe(false);
    expect(demoMonthly('2027-01', now).shifts).toHaveLength(0);
  });
  it('지난 호출은 그 달 보고서에만 나온다', () => {
    const dec = demoIncidents('2026-12', now);
    expect(dec.list.length).toBeGreaterThan(2);
    dec.list.forEach((i) => expect(dec.reports.get(i.id)?.disclaimer).toContain('법률상'));
  });
});
