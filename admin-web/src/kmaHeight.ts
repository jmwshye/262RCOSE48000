import type { KmaHeight } from './types';

/** 높이 범위 폭이 이보다 넓으면 숫자를 말하지 않는다. 앱 FloorEstimate.MAX_SPAN_M, 서버 too_wide와 같은 값(실측 전 가정값). */
const MAX_SPAN_M = 12;

/**
 * 서버 `GET /incidents/{id}/height` 결과를 한 줄로. 기준은 사고 난 사람이 출근한 곳이다(basis=check_in).
 * 항상 범위이고 1m 단위로 바깥쪽으로 맞춘다. 결과가 없거나 계산할 수 없으면 null(줄을 보이지 않음).
 * 예: "출근한 곳보다 약 8~13m 위", "출근한 곳보다 약 1m 아래~3m 위 · 정확도 낮음", "높이는 알 수 없어요"
 */
export function kmaHeightText(h: KmaHeight | null | undefined): string | null {
  if (!h) return null;
  if (h.status === 'too_wide') return '높이는 알 수 없어요';
  if (h.status !== 'ok' && h.status !== 'low_accuracy') return null;
  if (h.centerM === null || h.errorM === null) return null;
  if (2 * h.errorM > MAX_SPAN_M) return '높이는 알 수 없어요';
  // 기압을 높이로 바꿀 때 생기는 소수 끝자리(7.9999m) 때문에 한 칸 넓어지지 않게 1cm 단위로 먼저 맞춘다.
  const cm = (m: number) => Math.round(m * 100) / 100;
  const from = Math.floor(cm(h.centerM - h.errorM));
  const to = Math.ceil(cm(h.centerM + h.errorM));
  const r = (a: number, b: number) => (a === b ? `${a}` : `${a}~${b}`);
  const range = from >= 0 ? `약 ${r(from, to)}m 위` : to <= 0 ? `약 ${r(-to, -from)}m 아래` : `약 ${-from}m 아래~${to}m 위`;
  return `출근한 곳보다 ${range}${h.status === 'low_accuracy' ? ' · 정확도 낮음' : ''}`;
}

/** 구역 이름의 층. "A동 2층"→2, "지하 1층"·"B1층"→-1. 층이 없으면 null. 앱 zoneFloor와 같은 규칙. */
export function zoneFloor(zone: string | null | undefined): number | null {
  if (!zone) return null;
  const below = /(?:지하\s*|B)(\d+)(?!\s*동)/.exec(zone);
  if (below) return -Number(below[1]);
  const above = /(\d+)\s*층/.exec(zone);
  const n = above ? Number(above[1]) : 0;
  return n > 0 ? n : null;
}

/** 크게 어긋났는지만 보는 넉넉한 값(m). 앱 KmaHeight.kt와 같다. 층 수를 말하는 데 쓰지 않는다. */
const MAX_FLOOR_M = 6;
const BELOW_SLACK_M = 10;
const ABOVE_SLACK_M = 5;

/**
 * 기압 높이 범위가 구역의 층과 통째로 맞지 않는지(12/10 결정). 출근한 곳은 보통 지상 근처라고 본다.
 * 앱은 이때 찾아가는 동료에게 숫자 대신 "구역 층과 맞지 않아 확인 필요"를 보여 주고, 관리자 웹은 숫자를 기록으로 남긴다.
 */
export function heightContradictsFloor(h: KmaHeight | null | undefined, zone: string | null | undefined): boolean {
  if (!h || (h.status !== 'ok' && h.status !== 'low_accuracy') || h.centerM === null || h.errorM === null) return false;
  const floor = zoneFloor(zone);
  if (floor === null) return false;
  const low = floor > 0 ? -BELOW_SLACK_M : floor * MAX_FLOOR_M - BELOW_SLACK_M;
  const high = floor > 0 ? floor * MAX_FLOOR_M + ABOVE_SLACK_M : ABOVE_SLACK_M;
  return h.centerM + h.errorM < low || h.centerM - h.errorM > high;
}
