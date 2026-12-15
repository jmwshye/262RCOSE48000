// 시연용 보고서. 지어낸 출퇴근을 날짜·사람마다 같은 값이 나오게 만든다(새로고침해도 그대로).
import { DISCLAIMER, monthlyFrom, thisMonth, type IncidentListItem, type IncidentReport, type MonthlyReport, type WorkShift } from '../reports';
import type { Incident } from '../types';
import { kstDate } from '../zoneBoard';
import { demoSnapshot } from './demo';

const WAGE: Record<string, number> = {
  '형틀 목공': 230000, 철근공: 220000, 설비: 210000, 전기: 220000, 비계공: 240000, 타일공: 200000, 용접공: 230000, 도장공: 190000, 신호수: 170000,
};

/** 0~1, 같은 입력이면 같은 값 */
function rand(...keys: (string | number)[]) {
  let h = 2166136261;
  for (const ch of keys.join('|')) h = Math.imul(h ^ ch.charCodeAt(0), 16777619);
  return ((h >>> 0) % 10_000) / 10_000;
}

/** 한국 시각 hh:mm(분이 60을 넘어도 됨) */
const kstIso = (date: string, hh: number, mm: number) => new Date(Date.parse(`${date}T00:00:00+09:00`) + (hh * 60 + mm) * 60_000).toISOString();

export function demoMonthly(month: string, now = Date.now()): MonthlyReport {
  const today = kstDate(new Date(now).toISOString());
  if (month > thisMonth(now)) return monthlyFrom(month, []);
  const snap = demoSnapshot(now);
  const shifts: WorkShift[] = [];
  const [y, m] = month.split('-').map(Number);
  const days = new Date(Date.UTC(y, m, 0)).getUTCDate();
  for (let d = 1; d <= days; d++) {
    const date = `${month}-${String(d).padStart(2, '0')}`;
    if (date > today) break;
    const dow = new Date(`${date}T12:00:00+09:00`).getUTCDay();
    if (dow === 0) continue; // 일요일 쉼
    snap.workers.forEach((w, i) => {
      if (date === today) {
        if (!w.checkedInAt) return;
        const out = w.checkedOutAt;
        shifts.push(shift(w.userId, w.name, w.occupation, w.zone, date, w.checkedInAt, out, i, w.peerStatus !== 'pending' && w.peerStatus !== 'mismatch', w.peerStatus === 'photo_confirmed'));
        return;
      }
      if (rand(date, w.userId, 'absent') < (dow === 6 ? 0.45 : 0.1)) return;
      const inAt = kstIso(date, 6, 50 + Math.floor(rand(date, w.userId, 'in') * 35));
      const missingOut = rand(date, w.userId, 'out') < 0.04;
      const outAt = missingOut ? null : kstIso(date, 16, 50 + Math.floor(rand(date, w.userId, 'leave') * 40));
      const mutual = rand(date, w.userId, 'mutual') < 0.86;
      const photo = mutual && rand(date, w.userId, 'photo') < 0.72;
      shifts.push(shift(w.userId, w.name, w.occupation, w.zone, date, inAt, outAt, i, mutual, photo));
    });
  }
  return monthlyFrom(month, shifts);
}

function shift(userId: string, name: string, occupation: string, zone: string, workDate: string, inAt: string, outAt: string | null, i: number, mutual: boolean, photo: boolean): WorkShift {
  return {
    id: `${userId}-${workDate}`,
    userId,
    name,
    workDate,
    checkedInAt: inAt,
    checkedOutAt: outAt,
    occupation,
    zone,
    // 현장 책임자와 한 사람은 일당을 적지 않았다
    expectedWage: occupation === '현장 책임자' || i === 11 ? null : WAGE[occupation] ?? 200000,
    locationStatus: 'inside',
    safetyCheckAt: new Date(new Date(inAt).getTime() + 4 * 60_000).toISOString(),
    workedMinutes: outAt ? Math.round((new Date(outAt).getTime() - new Date(inAt).getTime()) / 60_000) - 60 : null, // 점심 1시간 제외
    mutuallyChecked: mutual,
    photoConfirmed: photo,
  };
}

/** 이번 달 이전 날짜에 있었던 호출 몇 건 + 오늘 호출 */
export function demoIncidents(month: string, now = Date.now()): { list: IncidentListItem[]; reports: Map<string, IncidentReport> } {
  const snap = demoSnapshot(now);
  const reports = new Map<string, IncidentReport>();
  const list: IncidentListItem[] = [];
  const add = (r: IncidentReport) => {
    if (r.workDate.slice(0, 7) !== month) return;
    reports.set(r.id, r);
    list.push({ id: r.id, workerName: r.workerName, zone: r.zone, source: r.source, status: r.status, createdAt: r.createdAt, closedAt: r.closedAt });
  };
  snap.incidents.forEach((i) => add(fromIncident(i, snap.site.name)));
  // 지난 날짜의 끝난 호출
  const day = (n: number) => kstDate(new Date(now - n * 86_400_000).toISOString());
  const past: [number, string, string, string, string | null][] = [
    [3, '배성우', '신호수', '지하주차장 램프', 'onsite_action_completed'],
    [6, '오세영', '타일공', '103동 1층', 'false_alarm'],
    [9, '강하늘', '도장공', '102동 옥상', 'no_help_needed'],
    [13, '김민수', '형틀 목공', '101동 3층', 'false_alarm'],
  ];
  past.forEach(([n, who, job, zone, res], k) => {
    const date = day(n);
    const at = kstIso(date, 10 + k, 12 + k * 7);
    const t = (s: number) => new Date(new Date(at).getTime() + s * 1000).toISOString();
    const selfOk = res === 'false_alarm';
    add({
      id: `past-${k}`, generatedAt: new Date(now).toISOString(), workerName: who, siteName: snap.site.name, occupation: job, zone, workDate: date,
      source: 'abnormal_movement', status: 'closed', createdAt: at, peakG: 4 + k, workerResponse: selfOk ? 'okay' : null, workerRespondedAt: selfOk ? t(7) : null,
      escalatedAt: selfOk ? null : t(15), acceptedAt: selfOk ? null : t(31), arrivedAt: selfOk ? null : t(102), observation: selfOk ? null : 'conscious', observedAt: selfOk ? null : t(118),
      closedAt: selfOk ? t(7) : t(420), resolution: res,
      recipients: selfOk ? [] : [
        { name: '동료(지정)', role: 'buddy', requestedAt: t(15), receivedAt: t(17), openedAt: t(24), acceptedAt: t(31), declinedAt: null },
        { name: '최현장', role: 'foreman', requestedAt: t(15), receivedAt: t(18), openedAt: t(40), acceptedAt: null, declinedAt: null },
      ],
      dialerOpenedAt: [], hasScenePhoto: !selfOk && k === 0,
      ppe: { status: k === 2 ? 'statement_only' : 'photo_confirmed', completedAt: kstIso(date, 7, 20), checks: [] },
      eventCount: selfOk ? 4 : 13, dataGaps: k === 2 ? [`${who} 보호구 확인은 사진 없는 진술`] : [], disclaimer: DISCLAIMER,
    });
  });
  list.sort((a, b) => b.createdAt.localeCompare(a.createdAt));
  return { list, reports };
}

function fromIncident(i: Incident, siteName: string): IncidentReport {
  const w = demoSnapshot().workers.find((x) => x.userId === i.worker.userId);
  const ppeStatus = w?.peerStatus === 'photo_confirmed' ? 'photo_confirmed' : w?.peerStatus === 'statement_only' ? 'statement_only' : w?.peerStatus === 'mismatch' ? 'mismatch' : 'incomplete';
  return {
    id: i.id, generatedAt: new Date().toISOString(), workerName: i.worker.name, siteName, occupation: w?.occupation ?? null, zone: i.zone,
    workDate: kstDate(i.detectedAt), source: i.source, status: i.status, createdAt: i.createdAt, peakG: i.peakG,
    workerResponse: i.workerResponse, workerRespondedAt: i.workerRespondedAt, escalatedAt: i.recipients[0]?.requestedAt ?? null,
    acceptedAt: i.recipients.find((r) => r.acceptedAt)?.acceptedAt ?? null, arrivedAt: i.arrivedAt, observation: i.observation, observedAt: i.observedAt,
    closedAt: i.closedAt, resolution: i.resolution,
    recipients: i.recipients.map((r) => ({ name: r.name, role: r.role, requestedAt: r.requestedAt, receivedAt: r.receivedAt, openedAt: r.openedAt, acceptedAt: r.acceptedAt, declinedAt: r.declinedAt })),
    dialerOpenedAt: i.dialOpenedAt ? [i.dialOpenedAt] : [], hasScenePhoto: false,
    ppe: { status: ppeStatus, completedAt: w?.checkedInAt ?? null, checks: [] },
    eventCount: 3 + i.recipients.length * 2,
    dataGaps: [
      ...(ppeStatus === 'statement_only' ? [`${i.worker.name} 보호구 확인은 사진 없는 진술`] : []),
      ...(ppeStatus === 'incomplete' || ppeStatus === 'mismatch' ? [`${i.worker.name} 사고 전 보호구 교차 확인 완료 기록 없음`] : []),
    ],
    disclaimer: DISCLAIMER,
  };
}
