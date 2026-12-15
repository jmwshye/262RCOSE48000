export const candidateLocationMaxAgeMs = 45_000;
const maxIncidentLocationAgeMs = 30_000;
const maxAccuracyMeters = 80;

export type Position = {
  latitude: number;
  longitude: number;
  accuracyMeters: number;
  capturedAt?: string;
  signalAt?: string;
};

/** 사고 위치를 잰 기준 시각. 같은 사건에 다시 온 신호가 위치를 바꿨으면 그 신호 시각, 아니면 사건 시각. */
export function locationTime(origin: Position | null, incidentAt: Date) {
  const at = origin?.signalAt ? Date.parse(origin.signalAt) : NaN;
  return Number.isNaN(at) ? incidentAt : new Date(at);
}

function usable(
  position: Position | null,
  at: Date,
  maxAgeMs: number,
): position is Position {
  if (!position?.capturedAt || position.accuracyMeters > maxAccuracyMeters)
    return false;
  const age = at.valueOf() - Date.parse(position.capturedAt);
  return age >= 0 && age <= maxAgeMs;
}

/**
 * 사고 위치와 후보 최근 위치 사이의 수평 거리(m). 어느 쪽이든 오래됐거나 정확도가 낮으면 undefined.
 * 사고 위치는 사건(다시 온 신호가 위치를 바꿨으면 그 신호) 기준 30초, 후보 위치는 지금 기준 45초 안의 값만 쓴다.
 */
export function distanceMeters(
  origin: Position | null,
  incidentAt: Date,
  fix: Position | null,
  now: Date,
): number | undefined {
  if (
    !usable(origin, locationTime(origin, incidentAt), maxIncidentLocationAgeMs)
  )
    return undefined;
  if (!usable(fix, now, candidateLocationMaxAgeMs)) return undefined;
  const rad = Math.PI / 180;
  const a = origin.latitude * rad;
  const b = fix.latitude * rad;
  const h =
    Math.sin((b - a) / 2) ** 2 +
    Math.cos(a) *
      Math.cos(b) *
      Math.sin(((fix.longitude - origin.longitude) * rad) / 2) ** 2;
  return 2 * 6_371_000 * Math.asin(Math.min(1, Math.sqrt(h)));
}

/** Candidates are already filtered to available workers in the incident's call area. */
export function closestCandidate<T extends { location: Position | null }>(
  origin: Position | null,
  incidentAt: Date,
  candidates: T[],
  now: Date,
): T | undefined {
  let closest: T | undefined;
  let minimum = Infinity;
  for (const candidate of candidates) {
    const distance = distanceMeters(
      origin,
      incidentAt,
      candidate.location,
      now,
    );
    if (distance === undefined || distance >= minimum) continue;
    minimum = distance;
    closest = candidate;
  }
  return closest;
}
