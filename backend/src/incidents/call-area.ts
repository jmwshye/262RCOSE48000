import { namedBuilding } from './building.js';
import { distanceMeters, type Position } from './candidate-selection.js';

/** 사고 위치에서 이 거리 안이면 작업 구역을 다르게 적었어도 호출 구역에 넣는다. */
export const nearbyMeters = 100;

type Incident = {
  zone: string | null;
  location: Position | null;
  createdAt: Date;
};
type Candidate = { zone: string | null; location: Position | null };

/**
 * 호출 구역. 가장 가까운 사람이 응답하지 않으면 한꺼번에 부르는 범위다(가장 가까운 한 명은 inBuilding 안에서 고른다).
 * 작업 구역은 작업자가 글자로 적어 정확하지 않으므로 두 가지로 본다.
 * - 사고 난 사람의 작업 구역에 "…동"이 있으면 같은 동이라고 적은 사람과, 적은 글자와 상관없이 사고 위치에서 100m 안에 있는 사람.
 * - "…동"이 없으면(동을 나누지 않는 현장이거나 글자로 알 수 없음) 현장 전체.
 */
export function callAreaOf(
  zone: string | null | undefined,
): 'building' | 'site' {
  return namedBuilding(zone) ? 'building' : 'site';
}

/** 같은 동이라고 적었는지. 동을 알 수 없으면 현장 전체. 가장 가까운 한 명은 이 안에서 고른다. */
export function inBuilding(c: { zone: string | null }, candidate: Candidate) {
  const building = namedBuilding(c.zone);
  return !building || namedBuilding(candidate.zone) === building;
}

export function inCallArea(c: Incident, candidate: Candidate, now: Date) {
  if (inBuilding(c, candidate)) return true;
  const distance = distanceMeters(
    c.location,
    c.createdAt,
    candidate.location,
    now,
  );
  return distance !== undefined && distance <= nearbyMeters;
}
