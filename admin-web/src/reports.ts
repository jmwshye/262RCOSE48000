// W-5 근로 기록 · W-6 보고서. 서버 보고서(backend/API.md 보고서)와 같은 칸 이름을 쓴다.

export type WorkShift = {
  id: string;
  userId: string;
  name: string;
  workDate: string;
  checkedInAt: string;
  checkedOutAt: string | null;
  occupation: string;
  zone: string;
  /** 작업자가 앱에 적은 예상 일당. 실제 지급액이 아니다. */
  expectedWage: number | null;
  locationStatus: string | null;
  safetyCheckAt: string | null;
  /** 퇴근이 기록된 근무만 분이 있다 */
  workedMinutes: number | null;
  mutuallyChecked: boolean;
  photoConfirmed: boolean;
};

export type WorkSummary = {
  workerDays: number;
  workedMinutes: number;
  incompleteShifts: number;
  expectedWageTotal: number | null;
  missingWages: number;
  selfChecks: number;
  mutualChecks: number;
  photoConfirmedChecks: number;
  statementOnlyChecks: number;
};

export type WorkerMonth = WorkSummary & { userId: string; name: string; pendingCorrections: number };

export type MonthlyReport = {
  month: string;
  disclaimer: string;
  summary: WorkSummary & { totalWorkers: number; pendingCorrections: number };
  workers: WorkerMonth[];
  shifts: WorkShift[];
  dataGaps: string[];
};

export type Evidence = 'photo' | 'statement' | 'missing_check' | 'missing_photo';
export type IncidentReport = {
  id: string;
  generatedAt: string;
  workerName: string;
  siteName: string;
  occupation: string | null;
  zone: string | null;
  workDate: string;
  source: 'abnormal_movement' | 'manual_help';
  status: string;
  createdAt: string;
  peakG: number | null;
  workerResponse: string | null;
  workerRespondedAt: string | null;
  escalatedAt: string | null;
  acceptedAt: string | null;
  arrivedAt: string | null;
  observation: string | null;
  observedAt: string | null;
  closedAt: string | null;
  resolution: string | null;
  recipients: { name: string; role: string; requestedAt: string | null; receivedAt: string | null; openedAt: string | null; acceptedAt: string | null; declinedAt: string | null }[];
  dialerOpenedAt: string[];
  hasScenePhoto: boolean;
  ppe: {
    status: 'photo_confirmed' | 'statement_only' | 'mismatch' | 'incomplete';
    completedAt: string | null;
    checks: { photographer: string; subject: string; at: string; outcome: string; evidence: Evidence }[];
  } | null;
  eventCount: number;
  dataGaps: string[];
  disclaimer: string;
};

export type IncidentListItem = { id: string; workerName: string; zone: string | null; source: string; status: string; createdAt: string; closedAt: string | null };

export const DISCLAIMER = '사람이 확인한 사실과 시스템 추정을 구분한 기록입니다. 사고 원인이나 법률상 의무 이행 여부를 확정하지 않습니다.';

/** 서버와 같은 규칙으로 합계를 낸다: 퇴근 미기록 근무와 일당 미입력은 합계에서 빼고 따로 센다. */
export function summarize(shifts: WorkShift[]): WorkSummary {
  const wages = shifts.filter((s) => s.expectedWage !== null);
  return {
    workerDays: shifts.length,
    workedMinutes: shifts.reduce((a, s) => a + (s.workedMinutes ?? 0), 0),
    incompleteShifts: shifts.filter((s) => s.workedMinutes === null).length,
    expectedWageTotal: wages.length ? wages.reduce((a, s) => a + s.expectedWage!, 0) : null,
    missingWages: shifts.length - wages.length,
    selfChecks: shifts.filter((s) => s.safetyCheckAt).length,
    mutualChecks: shifts.filter((s) => s.mutuallyChecked).length,
    photoConfirmedChecks: shifts.filter((s) => s.photoConfirmed).length,
    statementOnlyChecks: shifts.filter((s) => s.mutuallyChecked && !s.photoConfirmed).length,
  };
}

export function monthlyFrom(month: string, shifts: WorkShift[]): MonthlyReport {
  const byUser = new Map<string, WorkShift[]>();
  shifts.forEach((s) => byUser.set(s.userId, [...(byUser.get(s.userId) ?? []), s]));
  const workers = [...byUser.entries()]
    .map(([userId, list]) => ({ userId, name: list[0].name, pendingCorrections: 0, ...summarize(list) }))
    .sort((a, b) => a.name.localeCompare(b.name, 'ko'));
  const summary = summarize(shifts);
  return {
    month,
    disclaimer: DISCLAIMER,
    summary: { ...summary, totalWorkers: workers.length, pendingCorrections: 0 },
    workers,
    shifts,
    dataGaps: gapsOf(summary),
  };
}

export function gapsOf(s: WorkSummary): string[] {
  const out: string[] = [];
  if (s.incompleteShifts) out.push('퇴근 미기록. 해당 근무시간은 합산에서 제외');
  if (s.missingWages) out.push('예상 일당 미입력. 해당 일당은 합산에서 제외');
  if (s.workerDays > s.mutualChecks) out.push('상호 확인 완료 증빙이 없는 근로 기록 포함');
  return out;
}

export const hours = (min: number) => `${Math.floor(min / 60)}시간${min % 60 ? ` ${min % 60}분` : ''}`;
export const won = (n: number | null) => (n === null ? '미입력' : `${n.toLocaleString('ko-KR')}원`);

/** 이번 달(한국) "YYYY-MM" */
export const thisMonth = (now = Date.now()) => new Date(now + 9 * 3600_000).toISOString().slice(0, 7);
export function shiftMonth(month: string, delta: number) {
  const [y, m] = month.split('-').map(Number);
  const d = new Date(Date.UTC(y, m - 1 + delta, 1));
  return d.toISOString().slice(0, 7);
}
export const monthLabel = (month: string) => `${month.slice(0, 4)}년 ${Number(month.slice(5))}월`;

/** 근로 기록 CSV(엑셀에서 한글이 깨지지 않게 BOM을 붙인다) */
export function workCsv(r: MonthlyReport): string {
  const head = ['근무일', '이름', '직종', '구역', '출근', '퇴근', '근무(분)', '예상 일당(원, 실지급 아님)', '작업 전 점검', '교차 확인'];
  const t = (iso: string | null) => (iso ? new Date(iso).toLocaleTimeString('ko-KR', { timeZone: 'Asia/Seoul', hour12: false, hour: '2-digit', minute: '2-digit' }) : '');
  const rows = [...r.shifts]
    .sort((a, b) => a.workDate.localeCompare(b.workDate) || a.name.localeCompare(b.name, 'ko'))
    .map((s) => [s.workDate, s.name, s.occupation, s.zone, t(s.checkedInAt), t(s.checkedOutAt), s.workedMinutes ?? '', s.expectedWage ?? '', s.safetyCheckAt ? '함' : '안 함', s.photoConfirmed ? '사진' : s.mutuallyChecked ? '말로' : '없음']);
  const esc = (v: unknown) => {
    const x = String(v);
    return /[",\n]/.test(x) ? `"${x.replace(/"/g, '""')}"` : x;
  };
  return '﻿' + [head, ...rows].map((row) => row.map(esc).join(',')).join('\r\n');
}

export function saveBlob(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
