// NestJS 서버(backend/API.md)에서 읽는다. 서버에 아직 없는 칸은 snapshot.missing에 적어 화면이 알린다.
import type { Incident, Risk, Site, SitePlan, SiteSnapshot, TimelineEvent, Worker } from '../types';
import { zoneRequestTitle } from '../callSteps';

export type LiveConfig = { baseUrl: string; token: string; siteId: string };

export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string) {
    super(message);
  }
}

export async function call<T>(baseUrl: string, path: string, init: RequestInit & { token?: string } = {}): Promise<T> {
  const headers: Record<string, string> = { 'Content-Type': 'application/json' };
  if (init.token) headers.Authorization = `Bearer ${init.token}`;
  let res: Response;
  try {
    res = await fetch(baseUrl.replace(/\/$/, '') + path, { ...init, headers });
  } catch {
    throw new ApiError(0, 'NETWORK', '서버에 연결하지 못했어요. 주소와 서버 실행 여부, ADMIN_WEB_ORIGIN 설정을 확인하세요.');
  }
  const body = await res.json().catch(() => ({}));
  if (!res.ok) throw new ApiError(res.status, body?.error?.code ?? body?.code ?? String(res.status), body?.error?.message ?? body?.message ?? `요청 실패 (${res.status})`);
  return body as T;
}

export async function login(baseUrl: string, email: string, password: string) {
  return call<{ accessToken: string; user: { id: string; name: string } }>(baseUrl, '/auth/login', {
    method: 'POST',
    body: JSON.stringify({ email, password }),
  });
}

type MineSite = { id: string; name: string; code: string; role: 'worker' | 'foreman'; center: Site['center']; foremanName?: string | null };

/** 서버의 부지 도면(GET /sites/:siteId/plan). 아직 그리지 않았으면 null */
export async function serverPlan(cfg: LiveConfig): Promise<SitePlan | null> {
  const { plan } = await call<{ plan: SitePlan | null }>(cfg.baseUrl, `/sites/${cfg.siteId}/plan`, { token: cfg.token });
  return plan;
}

/** 부지 도면을 서버에 통째로 저장한다(반장만). 앱이 '가는 중' 화면에서 받아 쓴다. */
export async function putServerPlan(cfg: LiveConfig, plan: SitePlan): Promise<SitePlan> {
  const body = {
    boundary: plan.boundary,
    zones: plan.zones.map((z) => ({
      id: z.id,
      name: z.name,
      polygon: z.polygon,
      ...(z.floorsAbove ? { floorsAbove: z.floorsAbove } : {}),
      ...(z.floorsBelow ? { floorsBelow: z.floorsBelow } : {}),
      ...(z.floorHeightM ? { floorHeightM: z.floorHeightM } : {}),
    })),
  };
  const res = await call<{ plan: SitePlan }>(cfg.baseUrl, `/sites/${cfg.siteId}/plan`, { method: 'PUT', token: cfg.token, body: JSON.stringify(body) });
  return res.plan;
}

/** 반장인 현장만 관리자 화면에서 볼 수 있다 */
export async function foremanSites(baseUrl: string, token: string) {
  const { sites } = await call<{ sites: MineSite[] }>(baseUrl, '/sites/mine', { token });
  return sites.filter((s) => s.role === 'foreman');
}

// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Any = any;

/** 서버 audit 이벤트 type → 화면 문구. 모르는 type은 그대로 보여 준다. */
const TIMELINE_TITLES: Record<string, string> = {
  'attendance.check_in': '출근',
  'attendance.check_out': '퇴근',
  'attendance.site_linked': '현장 참여',
  'safety_check.saved': '작업 전 점검 저장',
  'safety_check.corrected': '작업 전 점검 수정',
  'safety_check.reviewed': '반장이 점검 확인',
  'work.check_in_answered': '안전 확인 응답',
  'work.high_risk_started': '고위험 작업 시작',
  'work.high_risk_ended': '고위험 작업 종료',
  'peer.assigned': '동료 배정',
  'peer.confirmed': '동료 교차 확인',
  'peer.mismatch': '교차 확인 · 보호구 불일치',
  'peer.remediated': '보호구 불일치 조치',
  'incident.signal_detected': '충격 감지',
  'incident.help_requested': '도움 요청',
  'incident.worker_safe': '본인 응답 “괜찮아요”',
  'incident.worker_unanswered': '본인 응답 없음(15초)',
  'incident.contacts_requested': '반장·지정 동료 호출',
  // 실제 문구는 details로 정한다(zoneRequestTitle).
  'incident.zone_requested': '주변 동료 호출',
  'incident.received': '호출 수신',
  'incident.opened': '호출 열람',
  'incident.accepted': '동료 수락',
  'incident.declined': '동료 거절',
  'incident.arrived': '동료 현장 도착',
  'incident.observation': '상태 확인',
  'incident.response_delayed': '30초 동안 수락 없음 · 호출 확대',
  'incident.no_responder': '수락자 없음',
  'incident.responder_unavailable': '수락자 대응 불가',
  'incident.retry': '다시 호출',
  'incident.dialer_opened': '119 전화 화면 열림',
  'incident.verification_overdue': '수락 뒤 2분 동안 상태 확인 없음',
  'incident.closed': '호출 종료',
  'risk.reported': '위험 신고',
  'risk.fix_requested': '위험 조치 요청',
  'risk.fixed': '위험 조치',
  'risk.rechecked': '위험 재확인',
  'correction.requested': '정정 요청',
};

function timelineKind(type: string): TimelineEvent['kind'] {
  if (type === 'incident.signal_detected' || type === 'incident.help_requested') return 'incident';
  if (type === 'incident.dialer_opened') return 'dial';
  if (type.startsWith('incident.')) return 'incident_update';
  if (type === 'risk.reported') return 'risk';
  if (type.startsWith('risk.')) return 'risk_update';
  if (type.startsWith('correction.')) return 'correction';
  if (type === 'attendance.check_out') return 'check_out';
  if (type.startsWith('attendance.')) return 'check_in';
  return 'peer_check';
}

function mapWorker(w: Any): Worker {
  return {
    userId: w.userId,
    buddyUserId: w.buddyUserId ?? null,
    name: w.name,
    occupation: w.occupation ?? '',
    zone: w.zone ?? '',
    attendanceId: w.attendanceId ?? null,
    checkedInAt: w.checkedInAt ?? null,
    checkedOutAt: w.checkedOutAt ?? null,
    locationStatus: w.locationStatus ?? null,
    device: typeof w.device === 'string' ? w.device : w.device?.state ?? null,
    checkInStatus: typeof w.checkInStatus === 'string' ? w.checkInStatus : w.checkInStatus?.state ?? null,
    peerStatus: w.peerStatus ?? 'pending',
    highRiskTask: w.highRiskTask ?? null,
  };
}

function mapIncident(i: Any): Incident {
  return {
    id: i.id,
    source: i.source,
    status: i.status,
    worker: { userId: i.worker?.id ?? i.worker?.userId ?? i.workerId, name: i.worker?.name ?? '' },
    zone: i.zone ?? null,
    detectedAt: i.detectedAt ?? i.createdAt,
    createdAt: i.createdAt,
    workerDueAt: i.workerDueAt ?? null,
    workerResponse: i.workerResponse ?? null,
    workerRespondedAt: i.workerRespondedAt ?? null,
    responderId: i.responderId ?? null,
    arrivedAt: i.arrivedAt ?? null,
    observation: i.observation ?? null,
    observedAt: i.observedAt ?? null,
    resolution: i.resolution ?? null,
    closedAt: i.closedAt ?? null,
    dialOpenedAt: i.dialIntents?.[0]?.openedAt ?? i.dialOpenedAt ?? null,
    peakG: i.peakG ?? null,
    location: i.location ?? null,
    recipients: (i.recipients ?? []).map((r: Any) => ({
      userId: r.userId,
      name: r.name ?? '',
      // 서버는 같은 동 동료를 'zone'으로 보낸다. 웹은 'zone_peer'로 쓴다(그대로 두면 이름 옆에 undefined가 찍혔다).
      role: r.role === 'zone' ? 'zone_peer' : r.role ?? (r.userId === i.foremanId ? 'foreman' : 'buddy'),
      requestedAt: r.requestedAt ?? null,
      sentAt: r.sentAt ?? null,
      receivedAt: r.receivedAt ?? null,
      openedAt: r.openedAt ?? null,
      acceptedAt: r.acceptedAt ?? null,
      declinedAt: r.declinedAt ?? null,
      delivery: r.delivery,
    })),
    assessment: i.assessment ?? null,
  };
}

function mapRisk(r: Any): Risk {
  return {
    id: r.id,
    title: r.title,
    category: r.category,
    zone: r.zone,
    status: r.status,
    anonymous: !!r.anonymous,
    reporterName: null,
    note: r.note ?? null,
    createdAt: r.createdAt,
    fixedAt: r.fixedAt ?? null,
    verifiedAt: r.verifiedAt ?? null,
    assigneeId: r.assigneeId ?? null,
    assigneeName: r.assigneeName ?? null,
    requestedAt: r.requestedAt ?? null,
    fixerName: r.fixerName ?? null,
    verifierName: r.verifierName ?? null,
    hasBeforePhoto: !!r.beforePhotoId,
    hasAfterPhoto: !!r.afterPhotoId,
  };
}

const me = new Map<string, Promise<string | null>>();
function myId(cfg: LiveConfig) {
  let p = me.get(cfg.token);
  if (!p) {
    p = call<{ user: { id: string } }>(cfg.baseUrl, '/auth/me', { token: cfg.token }).then(
      (r) => r.user.id,
      () => (me.delete(cfg.token), null),
    );
    me.set(cfg.token, p);
  }
  return p;
}

// 쓰기 동작. 서버가 권한과 상태를 다시 확인하므로 화면은 결과만 다시 읽는다.
export const liveRetryCall = (cfg: LiveConfig, incidentId: string) =>
  call(cfg.baseUrl, `/incidents/${incidentId}/retry`, { method: 'PUT', token: cfg.token, body: '{}' });
export const liveAssignRisk = (cfg: LiveConfig, riskId: string, assigneeId: string) =>
  call(cfg.baseUrl, `/sites/${cfg.siteId}/risks/${riskId}/request`, { method: 'PUT', token: cfg.token, body: JSON.stringify({ assigneeId }) });
export const liveSetBuddy = (cfg: LiveConfig, workerId: string, buddyId: string) =>
  call(cfg.baseUrl, `/sites/${cfg.siteId}/buddy-assignment`, { method: 'PUT', token: cfg.token, body: JSON.stringify({ workerId, buddyId }) });

/** 끝난 호출은 다시 바뀌지 않으니 한 번만 받아 둔다 */
const closedCache = new Map<string, Incident>();

const kstDay = (iso: string) => new Date(new Date(iso).getTime() + 9 * 3600_000).toISOString().slice(0, 10);

export async function liveSnapshot(cfg: LiveConfig): Promise<SiteSnapshot> {
  const o = { token: cfg.token };
  const s = `/sites/${cfg.siteId}`;
  const meP = myId(cfg);
  const [dash, ws, rs, mine, rep] = await Promise.all([
    call<Any>(cfg.baseUrl, `${s}/dashboard`, o),
    call<Any>(cfg.baseUrl, `${s}/workers`, o),
    call<Any>(cfg.baseUrl, `${s}/risks?limit=100`, o),
    call<{ sites: MineSite[] }>(cfg.baseUrl, '/sites/mine', o),
    call<Any>(cfg.baseUrl, `${s}/reports/incidents?limit=100`, o),
  ]);
  const workDate: string = dash.workDate;
  const tl = await call<Any>(cfg.baseUrl, `${s}/timeline?scope=site&day=${workDate}&limit=100`, o);

  // 진행 중 호출 + 오늘 끝난 호출
  const ids = new Set<string>((dash.activeCalls ?? []).map((c: Any) => c.id));
  for (const r of rep.incidents ?? []) if (kstDay(r.createdAt) === workDate) ids.add(r.id);
  const incidents = await Promise.all(
    [...ids].map(async (id) => {
      const hit = closedCache.get(id);
      if (hit) return hit;
      const i = mapIncident((await call<Any>(cfg.baseUrl, `/incidents/${id}`, o)).incident);
      // 기상청 기압 높이(시스템 추정). 없거나 실패해도 사건 화면은 그대로다.
      i.height = await call<Any>(cfg.baseUrl, `/incidents/${id}/height`, o)
        .then((r) => (r.height ? { status: String(r.height.status), centerM: r.height.centerM ?? null, errorM: r.height.errorM ?? null } : null))
        .catch(() => null);
      if (i.status === 'closed') closedCache.set(id, i);
      return i;
    }),
  );

  const workers = (ws.workers ?? []).map(mapWorker);
  const risks = (rs.risks ?? []).map(mapRisk);
  const nameOf = new Map<string, string>(workers.map((w: Worker) => [w.userId, w.name]));
  // 작업자 목록에는 반장이 빠져 있어 반장이 한 기록(재호출·배정)에 이름이 붙도록 더한다
  const foremanId = await meP;
  if (foremanId && dash.site?.foremanName) nameOf.set(foremanId, `반장 ${dash.site.foremanName}`);
  const riskOf = new Map<string, Risk>(risks.map((r: Risk) => [r.id, r]));
  const incOf = new Map<string, Incident>(incidents.map((i) => [i.id, i]));
  const timeline: TimelineEvent[] = (tl.events ?? []).map((e: Any) => {
    const type = String(e.type);
    const who = e.subjectId ? nameOf.get(e.subjectId) : undefined;
    const risk = riskOf.get(e.entityId);
    const inc = incOf.get(e.entityId);
    const base = TIMELINE_TITLES[type] ?? type;
    const actor = e.actorId ? nameOf.get(e.actorId) : undefined;
    let title: string;
    let detail: string;
    if (risk) {
      // 신고 관련 기록에는 사람 이름을 붙이지 않는다(익명 신고자 보호)
      title = `${base} · ${risk.title}`;
      detail = `${risk.zone}${risk.anonymous ? ' · 익명' : ''}`;
    } else if (type.startsWith('incident.')) {
      // subject는 당사자, actor는 실제로 한 사람(수락·도착한 동료 등)
      title = type === 'incident.zone_requested' ? zoneRequestTitle(e.details) : base;
      detail = [who && `당사자 ${who}`, actor && actor !== who && `${actor}`, inc?.zone].filter(Boolean).join(' · ');
    } else {
      title = who ? `${who} · ${base}` : base;
      detail = actor && actor !== who ? actor : '';
    }
    // 시스템 추정은 센서 감지뿐. 나머지 서버 자동 기록은 '자동 기록'
    const basis: TimelineEvent['basis'] = type === 'incident.signal_detected' ? 'system' : e.source === 'system' ? 'auto' : 'person';
    return {
      id: String(e.id),
      at: e.recordedAt,
      kind: timelineKind(type),
      title,
      detail,
      basis,
      correctionOf: e.correctsId ?? undefined,
    };
  });

  const site = dash.site ?? {};
  const center = mine.sites.find((x) => x.id === cfg.siteId)?.center ?? null;
  return {
    // 관리자 화면은 반장만 쓰므로 로그인한 사람이 곧 반장이다
    site: { id: cfg.siteId, name: site.name ?? '현장', code: site.code ?? '', center, foremanName: site.foremanName ?? null, foremanId },
    workDate,
    counts: dash.counts,
    workers,
    incidents,
    risks,
    timeline,
    missing: [
      'v1 판정: 서버가 아직 받지 않아 충격 감지는 "판정 없음"으로 셉니다',
      '현장 부지·동 경계: 서버 칸이 없어 이 브라우저에만 저장됩니다',
    ],
  };
}
