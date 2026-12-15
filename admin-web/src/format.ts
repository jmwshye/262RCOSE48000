import type { HighRiskTask, IncidentStatus, PeerStatus, RiskCategory, RiskStatus } from './types';

const KST = { timeZone: 'Asia/Seoul' } as const;

export const hhmm = (iso: string | null) =>
  iso ? new Date(iso).toLocaleTimeString('ko-KR', { ...KST, hour: '2-digit', minute: '2-digit', hour12: false }) : '—';

export const hhmmss = (iso: string | null) =>
  iso ? new Date(iso).toLocaleTimeString('ko-KR', { ...KST, hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false }) : '—';

export const longDate = (d: string | number) =>
  new Date(d).toLocaleDateString('ko-KR', { ...KST, year: 'numeric', month: 'long', day: 'numeric', weekday: 'long' });

/** "3분 12초", "4시간 20분" */
export function elapsed(fromIso: string, now = Date.now()): string {
  const s = Math.max(0, Math.floor((now - new Date(fromIso).getTime()) / 1000));
  if (s < 60) return `${s}초`;
  const m = Math.floor(s / 60);
  if (m < 60) return `${m}분 ${s % 60}초`;
  const h = Math.floor(m / 60);
  return `${h}시간 ${m % 60}분`;
}

/** 두 시각 사이 초. 한쪽이 없으면 null */
export const gapSec = (a: string | null, b: string | null) => (a && b ? (new Date(b).getTime() - new Date(a).getTime()) / 1000 : null);

export const secText = (s: number | null) => (s === null ? '—' : s < 60 ? `${s.toFixed(1)}초` : `${Math.floor(s / 60)}분 ${Math.round(s % 60)}초`);

export const STATUS_LABEL: Record<IncidentStatus, string> = {
  awaiting_worker: '본인 확인 중',
  calling: '동료 호출 중',
  unanswered: '수락자 없음',
  responding: '동료 이동 중',
  arrived: '동료 도착',
  closed: '종료',
};

export const RESOLUTION_LABEL: Record<string, string> = {
  false_alarm: '본인 응답으로 종료',
  no_help_needed: '도움 불필요',
  onsite_action_completed: '현장 조치 완료',
  handoff_confirmed: '인계 확인',
};

export const PEER_LABEL: Record<PeerStatus, string> = {
  pending: '확인 전',
  mismatch: '보호구 불일치',
  statement_only: '말로 확인',
  photo_confirmed: '사진 확인',
};

export const RISK_STATUS_LABEL: Record<RiskStatus, string> = {
  open: '미조치',
  awaiting_recheck: '재확인 대기',
  resolved: '완료',
};

export const RISK_CATEGORY_LABEL: Record<RiskCategory, string> = {
  fall: '추락',
  trip: '걸려 넘어짐',
  collision: '충돌',
  electric: '전기',
  other: '기타',
};

export const TASK_LABEL: Record<HighRiskTask, string> = {
  scaffold: '비계',
  ladder: '사다리',
  opening: '개구부',
  aerial_lift: '고소작업대',
};

export const ROLE_LABEL = { buddy: '지정 동료', foreman: '반장', zone_peer: '주변 동료' } as const;
