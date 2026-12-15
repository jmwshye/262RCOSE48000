import { contains, toLocal } from './geo';
import type { LatLng } from './types';

/** 서버 GET /sites/{siteId}/live-locations 의 작업자 한 줄. 출근 중인 사람만 온다. */
export type LiveWorker = {
  userId: string;
  name: string;
  occupation: string | null;
  attendanceId: string;
  checkedInAt: string;
  /** 출근 때 고른 구역(사람이 고른 값) */
  zone: string | null;
  device: { state: 'carried' | 'not_carried'; observedAt: string; receivedAt: string } | null;
  /** 시스템 추정. 받은 지 5분 넘으면 서버가 null로 보낸다 */
  location: { latitude: number; longitude: number; accuracyM: number; capturedAt: string } | null;
  call: { incidentId: string; role: 'subject' | 'responder' } | null;
};

export type LiveSnapshot = { now: string; workers: LiveWorker[] };

/** 위에서부터 먼저 맞는 하나. 숫자가 작을수록 목록 위에 온다. */
export const LIVE_STATES = ['calling', 'responding', 'lost', 'not_carried', 'no_location', 'uncertain', 'outside', 'stale', 'fresh'] as const;
export type LiveState = (typeof LIVE_STATES)[number];

export const FRESH_S = 120;
export const LOST_S = 300;
export const UNCERTAIN_M = 100;
export const ERROR_RING_M = 30;

/** 위치 나이(초). 위치가 있으면 잰 시각, 없으면 휴대 보고 시각 기준. 보고가 없으면 null */
export function ageSeconds(w: LiveWorker, nowMs: number): number | null {
  const at = w.location
    ? Date.parse(w.location.capturedAt)
    : w.device
      ? Math.min(Date.parse(w.device.observedAt), Date.parse(w.device.receivedAt))
      : NaN;
  return Number.isFinite(at) ? Math.max(0, (nowMs - at) / 1000) : null;
}

/** 점에서 다각형 경계선까지 가장 짧은 거리(m) */
export function distanceToBoundaryM(polygon: LatLng[], p: LatLng): number {
  if (polygon.length < 2) return Infinity;
  const pts = polygon.map((q) => toLocal(p, q));
  let best = Infinity;
  for (let i = 0; i < pts.length; i++) {
    const [ax, ay] = pts[i];
    const [bx, by] = pts[(i + 1) % pts.length];
    const dx = bx - ax, dy = by - ay;
    const len2 = dx * dx + dy * dy;
    const t = len2 === 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len2));
    best = Math.min(best, Math.hypot(ax + t * dx, ay + t * dy));
  }
  return best;
}

/** 경계 밖이고, 경계까지의 거리가 오차보다 클 때만 '경계 밖'이다. 경계가 없으면 판단하지 않는다 */
export function isOutside(boundary: LatLng[], w: LiveWorker): boolean {
  const loc = w.location;
  if (!loc || boundary.length < 3) return false;
  return !contains(boundary, loc) && distanceToBoundaryM(boundary, loc) > loc.accuracyM;
}

export function classify(w: LiveWorker, nowMs: number, boundary: LatLng[]): LiveState {
  if (w.call?.role === 'subject') return 'calling';
  if (w.call?.role === 'responder') return 'responding';
  const age = ageSeconds(w, nowMs);
  if (!w.device || age === null || age >= LOST_S) return 'lost';
  if (w.device.state === 'not_carried') return 'not_carried';
  if (!w.location) return 'no_location';
  if (w.location.accuracyM > UNCERTAIN_M) return 'uncertain';
  if (isOutside(boundary, w)) return 'outside';
  return age >= FRESH_S ? 'stale' : 'fresh';
}

/** 도면에 점을 찍는 상태 */
export function drawn(state: LiveState, w: LiveWorker): boolean {
  if (!w.location) return false;
  return state === 'calling' || state === 'responding' || state === 'outside' || state === 'stale' || state === 'fresh';
}

/** 오차 원을 그릴 반지름(m). 30m 이하면 그리지 않는다 */
export function errorRingM(state: LiveState, w: LiveWorker): number | null {
  if (!drawn(state, w) || !w.location || w.location.accuracyM <= ERROR_RING_M) return null;
  return w.location.accuracyM;
}

/** 머리줄의 '확인 필요' 인원: 끊김·휴대 안 함·경계 밖 */
export const NEEDS_CHECK: LiveState[] = ['lost', 'not_carried', 'outside'];

export function agoLabel(seconds: number): string {
  if (seconds < 10) return '방금';
  if (seconds < 60) return `${Math.floor(seconds / 10) * 10}초 전`;
  if (seconds < 3600) return `${Math.floor(seconds / 60)}분 전`;
  return '1시간 넘음';
}

const ORDER = new Map(LIVE_STATES.map((s, i) => [s, i]));
export const rank = (s: LiveState) => ORDER.get(s)!;

export function sortWorkers<T extends { state: LiveState; w: LiveWorker }>(rows: T[]): T[] {
  return [...rows].sort((a, b) => rank(a.state) - rank(b.state) || a.w.name.localeCompare(b.w.name, 'ko'));
}

export type ScreenPoint = { id: string; x: number; y: number; state: LiveState; name: string };
export type Cluster = { x: number; y: number; members: ScreenPoint[] };

/**
 * 화면 거리 [radiusPx] 미만인 점을 묶는다. 상태 순위 → 이름 순으로 돌며 이미 있는 묶음의 첫 점과 가까우면 넣는다.
 * 호출 대상은 묶지 않고, 경계 밖은 경계 밖끼리만 묶는다.
 */
export function clusterPoints(points: ScreenPoint[], radiusPx = 24): Cluster[] {
  const ordered = [...points].sort((a, b) => rank(a.state) - rank(b.state) || a.name.localeCompare(b.name, 'ko'));
  const groups: Cluster[] = [];
  for (const p of ordered) {
    const home = p.state === 'calling'
      ? undefined
      : groups.find((g) => {
          const lead = g.members[0];
          if (lead.state === 'calling' || (lead.state === 'outside') !== (p.state === 'outside')) return false;
          return Math.hypot(lead.x - p.x, lead.y - p.y) < radiusPx;
        });
    if (home) home.members.push(p);
    else groups.push({ x: p.x, y: p.y, members: [p] });
  }
  return groups;
}

export const STATE_TEXT: Record<LiveState, string> = {
  calling: '호출 중',
  responding: '가는 중',
  lost: '신호 끊김',
  not_carried: '폰을 몸에 지니지 않음',
  no_location: '위치 없음 (권한 꺼짐 또는 GPS 못 잡음)',
  uncertain: '위치 불확실',
  outside: '경계 밖 (시스템 추정)',
  stale: '오래됨',
  fresh: '최신',
};
