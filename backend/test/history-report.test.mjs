import assert from 'node:assert/strict';
import test from 'node:test';
import {
  historyTotals,
  historyUses,
  incidentTimeline,
  makeHistoryPdf,
} from '../dist/reports/history-report.js';

// 디지털 근로·안전 이력서(12/14). DB 없이 문서 규칙만 확인한다.
const incident = {
  id: '11111111-1111-4111-8111-111111111111',
  siteName: '시험 현장',
  zone: 'A동 2층',
  source: 'abnormal_movement',
  status: 'closed',
  createdAt: '2026-12-10T05:02:11Z',
  peakG: 3.42,
  workerResponse: null,
  workerRespondedAt: null,
  escalatedAt: '2026-12-10T05:02:27Z',
  acceptedAt: '2026-12-10T05:02:58Z',
  arrivedAt: '2026-12-10T05:05:40Z',
  observation: 'conscious',
  observedAt: '2026-12-10T05:06:02Z',
  resolution: 'handoff_confirmed',
  closedAt: '2026-12-10T05:31:15Z',
};
const shift = (day, out) => ({
  id: 'shift-' + day,
  workDate: '2026-12-' + day,
  siteName: '시험 현장',
  occupation: '설비',
  zone: 'A동',
  checkedInAt: `2026-12-${day}T22:40:00Z`,
  checkedOutAt: out ? `2026-12-${day}T08:10:00Z` : null,
  workedMinutes: out ? 570 : null,
  locationStatus: 'inside',
  safetyCheckAt: `2026-12-${day}T22:50:00Z`,
  mutuallyChecked: true,
  photoConfirmed: day !== '02',
});
const doc = {
  documentId: 'H-261201-TEST0001',
  fingerprint: 'a'.repeat(64),
  generatedAt: new Date('2026-12-14T00:00:00Z'),
  period: { from: '2026-12-01', to: '2026-12-14' },
  workerName: '김시험',
  siteScope: null,
  shifts: [shift('01', true), shift('02', true), shift('03', false)],
  incidents: [incident],
  events: { total: 10, human: 6, system: 4 },
  corrections: [],
  gaps: [],
};

test('센서 신호는 시스템 추정, 사람이 한 일은 사람 확인으로 나눈다', () => {
  const rows = incidentTimeline(incident);
  assert.equal(rows[0].evidence, '시스템 추정');
  assert.match(rows[0].what, /최대 충격 3\.4G/);
  assert.equal(
    rows.find((r) => r.what.includes('호출')).evidence,
    '시스템 기록',
  );
  for (const r of rows.filter((r) =>
    /수락|도착|현장 상태|대응 종료/.test(r.what),
  ))
    assert.equal(r.evidence, '사람 확인');
  const manual = incidentTimeline({ ...incident, source: 'manual_help' });
  assert.equal(manual[0].evidence, '사람 확인');
});

test('퇴근 미기록 날은 근무 시간 합계에서 뺀다', () => {
  const t = historyTotals(doc);
  assert.equal(t.workDays, 3);
  assert.equal(t.workedMinutes, 1140);
  assert.equal(t.openShifts, 1);
  assert.equal(t.mutualChecks, 3);
  assert.equal(t.photoChecks, 2);
});

test('쓸 곳마다 근거 법령을 적는다', () => {
  assert.ok(historyUses.length >= 6);
  for (const u of historyUses) assert.match(u.basis, /법|조/);
});

test('PDF를 만든다', async () => {
  const bytes = await makeHistoryPdf(doc);
  assert.equal(bytes.subarray(0, 5).toString(), '%PDF-');
  assert.ok(bytes.length > 10_000);
});
