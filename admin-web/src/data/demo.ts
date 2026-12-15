// 시연 데이터. 이름·현장·좌표는 모두 지어낸 값이다. 시간은 지금 시각을 기준으로 만든다.
import type { Incident, LatLng, Recipient, Risk, SitePlan, SiteSnapshot, TimelineEvent, Worker } from '../types';
import { kstDate } from '../zoneBoard';

const C: LatLng = { latitude: 37.5418, longitude: 127.0565 };
/** 원점에서 동쪽 e m, 북쪽 n m */
const at = (e: number, n: number): LatLng => ({
  latitude: C.latitude + (n / 6_371_000) * (180 / Math.PI),
  longitude: C.longitude + (e / (6_371_000 * Math.cos((C.latitude * Math.PI) / 180))) * (180 / Math.PI),
});
const rect = (e: number, n: number, w: number, h: number) => [at(e, n), at(e + w, n), at(e + w, n - h), at(e, n - h)];

export const DEMO_SITE_ID = 'demo-site';

export const demoPlan = (): SitePlan => ({
  boundary: [at(-110, 75), at(95, 80), at(105, -70), at(-20, -82), at(-115, -40)],
  zones: [
    { id: 'z101', name: '101동', polygon: rect(-90, 60, 55, 45), floorsAbove: 10, floorsBelow: 2 },
    { id: 'z102', name: '102동', polygon: rect(-15, 62, 55, 45), floorsAbove: 10, floorsBelow: 2, floorHeightM: 3.2 },
    { id: 'z103', name: '103동', polygon: rect(55, 55, 35, 75), floorsAbove: 8, floorsBelow: 2 },
    { id: 'zpk', name: '지하주차장 램프', polygon: rect(-85, -5, 110, 30), floorsAbove: 1, floorsBelow: 2 },
    { id: 'zof', name: '가설사무소', polygon: rect(40, -45, 45, 22), floorsAbove: 2 },
  ],
  updatedAt: null,
});

const names = ['김민수', '박철수', '이영호', '정수진', '최현장', '한지훈', '오세영', '윤도현', '강하늘', '서민재', '임채원', '조은호', '배성우', '문가람', '신동욱'];
const jobs = ['형틀 목공', '철근공', '설비', '전기', '현장 책임자', '비계공', '타일공', '용접공', '도장공', '철근공', '형틀 목공', '설비', '신호수', '전기', '비계공'];
const zones = ['101동 3층', '102동 4층', '102동 4층', '103동 2층', '가설사무소', '101동 5층', '103동 1층', '지하주차장 램프', '102동 옥상', '101동 3층', '103동 2층', '지하주차장 램프', '101동 1층', '102동 2층', '자재 야적장'];
const peer: Worker['peerStatus'][] = ['photo_confirmed', 'photo_confirmed', 'statement_only', 'mismatch', 'photo_confirmed', 'pending', 'photo_confirmed', 'statement_only', 'photo_confirmed', 'photo_confirmed', 'pending', 'photo_confirmed', 'statement_only', 'photo_confirmed', 'pending'];

const iso = (ms: number) => new Date(ms).toISOString();

/** 시연이 시작된 때. 진행 중 호출이 이 시각부터 흘러간다. */
const demoStartedAt = Date.now();

/** 시연 화면에서 누른 동작. 이 탭에만 남고 새로고침하면 사라진다. 알림은 보내지 않는다. */
const edits = {
  buddy: new Map<string, string>(),
  peerReset: new Set<string>(),
  risk: new Map<string, { assigneeId: string; name: string; at: string }>(),
  log: [] as TimelineEvent[],
};
const FOREMAN = 'u4';

/** 서버와 같은 규칙: 두 사람을 서로 짝짓고, 원래 짝이던 사람은 반장이 확인한다. 새 짝과는 교차 확인을 다시 한다. */
export function demoSetBuddy(workerId: string, buddyId: string, now = Date.now()) {
  const s = demoSnapshot(now);
  if (workerId === buddyId) throw new Error('다른 동료를 선택해 주세요.');
  const active = s.workers.filter((w) => w.checkedInAt && !w.checkedOutAt);
  const first = active.find((w) => w.userId === workerId);
  const second = active.find((w) => w.userId === buddyId);
  if (!first || (!second && buddyId !== FOREMAN)) throw new Error('지금 출근해 있는 사람끼리만 짝지을 수 있어요.');
  if (workerId === FOREMAN) throw new Error('작업자를 먼저 선택하고 반장을 확인 담당으로 지정해 주세요.');
  if (first.buddyUserId === buddyId && (buddyId === FOREMAN || second?.buddyUserId === workerId)) return;
  for (const w of active) {
    if (w.userId === workerId || w.userId === FOREMAN || w.userId === buddyId) continue;
    if (w.buddyUserId === workerId || (buddyId !== FOREMAN && w.buddyUserId === buddyId)) {
      edits.buddy.set(w.userId, FOREMAN);
      edits.peerReset.add(w.userId);
    }
  }
  edits.buddy.set(workerId, buddyId);
  edits.peerReset.add(workerId);
  if (second && buddyId !== FOREMAN) {
    edits.buddy.set(buddyId, workerId);
    edits.peerReset.add(buddyId);
  }
  const buddyName = buddyId === FOREMAN ? '반장' : second!.name;
  edits.log.push({ id: `ed-${edits.log.length}`, at: iso(now), kind: 'peer_check', title: `${first.name} · 동료 배정`, detail: `새 짝 ${buddyName} · 반장이 바꿈`, basis: 'person' });
}

/** 미조치 신고에만 담당을 정한다. 시연이라 담당자에게 알림은 가지 않는다. */
export function demoAssignRisk(riskId: string, assigneeId: string, now = Date.now()) {
  const s = demoSnapshot(now);
  const r = s.risks.find((x) => x.id === riskId);
  const w = s.workers.find((x) => x.userId === assigneeId);
  if (!r || !w) throw new Error('신고나 담당자를 찾지 못했어요.');
  if (r.status !== 'open') throw new Error('상태가 바뀌었어요. 미조치 신고만 담당을 정할 수 있어요.');
  if (r.assigneeId === assigneeId && r.requestedAt) return;
  edits.risk.set(riskId, { assigneeId, name: w.name, at: iso(now) });
  // 위험 신고 기록에는 사람 이름을 붙이지 않는다(타임라인 규칙과 같음)
  edits.log.push({ id: `ed-${edits.log.length}`, at: iso(now), kind: 'risk_update', title: `위험 조치 요청 · ${r.title}`, detail: r.zone, basis: 'person' });
}

export function demoSnapshot(now = Date.now()): SiteSnapshot {
  const min = 60_000;
  const workStart = now - 4.2 * 60 * min;
  const workers: Worker[] = names.map((name, i) => {
    const absent = i === 14;
    const left = i === 13;
    return {
      userId: `u${i}`,
      buddyUserId: i === 4 ? null : `u${i % 2 === 0 ? i + 1 : i - 1}`,
      name,
      occupation: jobs[i],
      zone: zones[i],
      attendanceId: absent ? null : `a${i}`,
      checkedInAt: absent ? null : iso(workStart + i * 2.5 * min),
      checkedOutAt: left ? iso(now - 35 * min) : null,
      locationStatus: absent ? null : i === 12 ? 'unknown' : 'inside',
      device: absent ? null : i === 7 ? 'unverified' : i === 10 ? 'not_carried' : 'carried',
      checkInStatus: null,
      peerStatus: absent ? 'pending' : peer[i],
      highRiskTask: i === 8 ? 'aerial_lift' : i === 5 ? 'scaffold' : null,
    };
  });
  workers.forEach((w) => {
    if (edits.buddy.has(w.userId)) w.buddyUserId = edits.buddy.get(w.userId)!;
    if (edits.peerReset.has(w.userId)) w.peerStatus = 'pending';
  });

  const rcp = (userId: string, role: Recipient['role'], t0: number, steps: Partial<Record<'sent' | 'received' | 'opened' | 'accepted' | 'declined', number>>): Recipient => {
    const w = workers.find((x) => x.userId === userId)!;
    const s = (k: keyof typeof steps) => (steps[k] !== undefined && t0 + steps[k]! * 1000 <= now ? iso(t0 + steps[k]! * 1000) : null);
    return { userId, name: w.name, role, requestedAt: iso(t0), sentAt: s('sent'), receivedAt: s('received'), openedAt: s('opened'), acceptedAt: s('accepted'), declinedAt: s('declined') };
  };

  // 진행 중 호출: 화면을 연 뒤에도 수락 → 도착 → 상태 확인으로 흘러간다.
  const t = demoStartedAt - 55_000; // 감지 시각
  const calling = t + 15_000; // 본인 응답 15초 뒤 호출
  const elapsed = (now - t) / 1000;
  const live: Incident = {
    id: 'i-live',
    source: 'abnormal_movement',
    status: elapsed < 15 ? 'awaiting_worker' : elapsed < 28 ? 'calling' : elapsed < 95 ? 'responding' : 'arrived',
    worker: { userId: 'u2', name: '이영호' },
    zone: '102동 4층',
    detectedAt: iso(t),
    createdAt: iso(t + 400),
    workerDueAt: iso(calling),
    workerResponse: null,
    workerRespondedAt: null,
    responderId: elapsed >= 28 ? 'u3' : null,
    arrivedAt: elapsed >= 95 ? iso(t + 95_000) : null,
    observation: elapsed >= 118 ? 'conscious' : null,
    observedAt: elapsed >= 118 ? iso(t + 118_000) : null,
    resolution: null,
    closedAt: null,
    dialOpenedAt: elapsed >= 121 ? iso(t + 121_000) : null,
    peakG: 6.8,
    location: { ...at(5, 40), accuracyMeters: 9 },
    recipients: [
      rcp('u3', 'buddy', calling, { sent: 0.6, received: 1.8, opened: 6.1, accepted: 13.2 }),
      rcp('u4', 'foreman', calling, { sent: 0.6, received: 2.4, opened: 9.7 }),
      rcp('u1', 'zone_peer', calling, { sent: 0.7, received: 3.1 }),
    ],
    assessment: {
      version: 'v1',
      kind: 'HEIGHT_DROP',
      reasons: ['충격 직전 0.72초 동안 거의 무게가 없었어요', '기압으로 약 3m 아래로 이동했어요', '충격 뒤 폰이 거의 움직이지 않아요'],
      freeFallMs: 720,
      pressureDropM: 3.1,
      dropFromM: 2.0,
      dropToM: 4.0,
    },
    // 점심 복귀 때(45분 전) 맞춘 기준값보다 약 9.5m 위(폰을 들고 맞췄으니 1층 바닥에서 약 10.5m). 한 폰만으로 본 추정이라 높이 범위로 보이고, 102동은 층 높이(3.2m)를 입력해 두어 괄호로 층 범위가 붙는다.
    pressure: { baselineHpa: 1012.4, nowHpa: 1012.4 - 9.5 / 8.3, baselineAt: iso(t - 45 * min) },
  };

  const closed = (id: string, worker: number, minutesAgo: number, kind: NonNullable<Incident['assessment']>['kind'], zone: string, end: Partial<Incident>, reasons: string[]): Incident => {
    const d = now - minutesAgo * min;
    const w = workers[worker];
    return {
      id, source: 'abnormal_movement', status: 'closed', worker: { userId: w.userId, name: w.name }, zone,
      detectedAt: iso(d), createdAt: iso(d + 300), workerDueAt: iso(d + 15_000), workerResponse: null, workerRespondedAt: null,
      responderId: null, arrivedAt: null, observation: null, observedAt: null, resolution: null, closedAt: iso(d + 4 * min),
      dialOpenedAt: null, peakG: 4.2, location: null, recipients: [], assessment: { version: 'v1', kind, reasons }, ...end,
    };
  };

  const incidents: Incident[] = [
    live,
    closed('i-1', 0, 38, 'PHONE_SEPARATED', '101동 3층', { workerResponse: 'okay', workerRespondedAt: iso(now - 38 * min + 6000), resolution: 'false_alarm', closedAt: iso(now - 38 * min + 6000), location: { ...at(-60, 40), accuracyMeters: 12 } },
      ['충격 직전 0.31초 동안 거의 무게가 없었어요', '기압 변화가 거의 없어요', '충격 전 화면이 켜져 있었어요']),
    closed('i-2', 6, 112, 'ON_BODY', '103동 1층', { responderId: 'u7', arrivedAt: iso(now - 110 * min), observation: 'conscious', observedAt: iso(now - 109 * min), resolution: 'no_help_needed', confirmedFloor: 1,
      recipients: [rcp('u7', 'buddy', now - 112 * min + 15_000, { sent: 0.5, received: 1.4, opened: 5, accepted: 9 }), rcp('u4', 'foreman', now - 112 * min + 15_000, { sent: 0.5, received: 2.2, opened: 14 })] },
      ['떨어지는 구간 없이 큰 충격만 있었어요', '주머니 안(어둡고 가까움)이었어요']),
    closed('i-3', 9, 171, 'UNKNOWN', '101동 3층', { workerResponse: 'okay', workerRespondedAt: iso(now - 171 * min + 9000), resolution: 'false_alarm', closedAt: iso(now - 171 * min + 9000) },
      ['충격 앞 센서 기록이 짧아 판단 근거가 부족해요']),
    closed('i-4', 1, 205, 'PHONE_SEPARATED', '102동 4층', { workerResponse: 'okay', workerRespondedAt: iso(now - 205 * min + 4000), resolution: 'false_alarm', closedAt: iso(now - 205 * min + 4000) },
      ['충격 직전 0.28초 동안 거의 무게가 없었어요', '충격 전 화면이 켜져 있었어요']),
    closed('i-y', 5, 26 * 60, 'ON_BODY', '101동 5층', { resolution: 'no_help_needed' }, ['떨어지는 구간 없이 큰 충격만 있었어요']),
    // 지난 며칠: 같은 층에서 여러 사람에게 반복된 충격 감지(괜찮다고 답함)
    closed('i-w1', 12, 3 * 24 * 60 + 70, 'ON_BODY', '101동 3층', { workerResponse: 'okay', resolution: 'false_alarm' }, ['떨어지는 구간 없이 큰 충격만 있었어요']),
    closed('i-w2', 1, 5 * 24 * 60 + 200, 'PHONE_SEPARATED', '102동 4층', { workerResponse: 'okay', resolution: 'false_alarm' }, ['충격 전 화면이 켜져 있었어요']),
    closed('i-w3', 11, 2 * 24 * 60 + 30, 'ON_BODY', '지하주차장 램프', { responderId: 'u7', arrivedAt: iso(now - (2 * 24 * 60 + 28) * min), resolution: 'no_help_needed', confirmedFloor: -1 }, ['주머니 안(어둡고 가까움)이었어요']),
  ];

  const risk = (id: string, title: string, category: Risk['category'], zone: string, minutesAgo: number, status: Risk['status'], extra: Partial<Risk> = {}): Risk => ({
    id, title, category, zone, status, anonymous: false, reporterName: null, note: null, createdAt: iso(now - minutesAgo * min),
    fixedAt: null, verifiedAt: null, assigneeId: null, assigneeName: null, requestedAt: null, fixerName: null, verifierName: null, hasBeforePhoto: true, hasAfterPhoto: false, ...extra,
  });
  const risks: Risk[] = [
    risk('r1', '4층 개구부 덮개 미설치', 'fall', '102동 4층 동측', 262, 'open', { anonymous: true, note: '덮개가 한쪽으로 밀려 있어요', assigneeId: 'u4', assigneeName: '최현장', requestedAt: iso(now - 250 * min) }),
    risk('r2', '계단참 자재 적치', 'trip', '101동 3층 계단', 41, 'open'),
    risk('r3', '임시 분전반 문 열림', 'electric', '103동 2층', 128, 'awaiting_recheck', { fixedAt: iso(now - 20 * min), fixerName: '정수진', hasAfterPhoto: true }),
    risk('r4', '램프 진입부 신호수 부재', 'collision', '지하주차장 램프', 300, 'resolved', { fixedAt: iso(now - 250 * min), verifiedAt: iso(now - 240 * min), fixerName: '배성우', verifierName: '조은호', hasAfterPhoto: true, anonymous: true }),
    risk('r5', '안전난간 고정 볼트 풀림', 'fall', '101동 5층', 95, 'open', { assigneeId: 'u5', assigneeName: '한지훈', requestedAt: iso(now - 80 * min) }),
    risk('r6', '슬래브 단부 안전난간 없음', 'fall', '102동 7층', 30 * 60, 'open', { anonymous: true }),
  ].map((r) => {
    const e = edits.risk.get(r.id);
    return e && r.status === 'open' ? { ...r, assigneeId: e.assigneeId, assigneeName: e.name, requestedAt: e.at } : r;
  });

  const active = workers.filter((w) => w.checkedInAt && !w.checkedOutAt);
  const workDate = kstDate(iso(now));
  const tl: TimelineEvent[] = [];
  const push = (e: TimelineEvent) => tl.push(e);
  workers.forEach((w) => {
    if (w.checkedInAt) push({ id: `ci-${w.userId}`, at: w.checkedInAt, kind: 'check_in', title: `${w.name} 출근`, detail: `${w.zone} · 현장 안 위치 확인`, basis: 'person' });
    if (w.checkedOutAt) push({ id: `co-${w.userId}`, at: w.checkedOutAt, kind: 'check_out', title: `${w.name} 퇴근`, detail: w.zone, basis: 'person' });
  });
  workers.filter((w) => w.peerStatus === 'photo_confirmed' && w.checkedInAt).forEach((w, k) =>
    push({ id: `pc-${w.userId}`, at: iso(new Date(w.checkedInAt!).getTime() + (6 + k) * min), kind: 'peer_check', title: `${w.name} · 동료 교차 확인`, detail: '보호구 사진 확인', basis: 'person' }));
  incidents.filter((i) => kstDate(i.detectedAt) === workDate).forEach((i) => {
    push({ id: `in-${i.id}`, at: i.detectedAt, kind: 'incident', title: `충격 감지 · ${i.zone}`, detail: `${i.assessment ? KIND_LABEL[i.assessment.kind] : '판정 없음'} · 시스템 추정`, basis: 'system' });
    if (i.workerRespondedAt) push({ id: `wr-${i.id}`, at: i.workerRespondedAt, kind: 'incident_update', title: `${i.worker.name} 본인 응답 “괜찮아요”`, detail: '15초 안 응답 · 호출 없이 종료', basis: 'person' });
    if (i.arrivedAt) push({ id: `ar-${i.id}`, at: i.arrivedAt, kind: 'incident_update', title: '수락한 동료 현장 도착', detail: i.zone ?? '', basis: 'person' });
    if (i.observedAt) push({ id: `ob-${i.id}`, at: i.observedAt, kind: 'incident_update', title: `상태 확인 · ${OBS_LABEL[i.observation!]}`, detail: '도착한 동료가 확인', basis: 'person' });
    if (i.dialOpenedAt) push({ id: `dl-${i.id}`, at: i.dialOpenedAt, kind: 'dial', title: '119 전화 화면 열림', detail: '통화·신고 여부는 기록하지 않아요', basis: 'person' });
  });
  risks.forEach((r) => {
    push({ id: `rk-${r.id}`, at: r.createdAt, kind: 'risk', title: `위험 신고 · ${r.title}`, detail: `${r.zone}${r.anonymous ? ' · 익명' : ''}`, basis: 'person' });
    if (r.fixedAt) push({ id: `rf-${r.id}`, at: r.fixedAt, kind: 'risk_update', title: `조치 완료 · ${r.title}`, detail: '조치 후 사진 첨부', basis: 'person' });
  });
  push({ id: 'cr-1', at: iso(now - 150 * min), kind: 'correction', title: '정정 기록 추가', detail: '한지훈 출근 구역 101동 4층 → 101동 5층 (원본 유지)', basis: 'person', correctionOf: 'ci-u5' });
  tl.push(...edits.log);
  tl.sort((a, b) => b.at.localeCompare(a.at));

  return {
    site: { id: DEMO_SITE_ID, name: '모의 현장 · 공동주택 신축', code: 'DEMO-01', center: C, foremanName: '최현장', foremanId: FOREMAN },
    workDate,
    counts: {
      members: workers.length,
      attended: workers.filter((w) => w.checkedInAt).length,
      crossChecked: workers.filter((w) => w.peerStatus === 'photo_confirmed' || w.peerStatus === 'statement_only').length,
      photoConfirmed: workers.filter((w) => w.peerStatus === 'photo_confirmed').length,
      unverified: active.filter((w) => w.device === 'unverified').length,
      openRisks: risks.filter((r) => r.status === 'open').length,
      pendingSafetyReviews: 1,
    },
    workers,
    incidents,
    risks,
    timeline: tl,
    missing: [],
  };
}

export const KIND_LABEL: Record<string, string> = {
  HEIGHT_DROP: '높은 곳에서 떨어졌을 가능성',
  PHONE_SEPARATED: '폰만 떨어졌을 가능성',
  ON_BODY: '몸에 지닌 채 충격',
  UNKNOWN: '판단 근거 부족',
  NONE: '판정 없음',
};

export const OBS_LABEL: Record<string, string> = {
  unconscious: '의식 없음',
  immobile: '움직이지 못함',
  conscious: '의식 있음',
  appears_safe: '안전해 보임',
};
