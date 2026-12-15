import type { LatLng } from './types';

const EARTH_M = 6_371_000;
const rad = (d: number) => (d * Math.PI) / 180;

/** 현장 크기(수백 m)에서는 평면으로 봐도 된다. 원점 기준 (동쪽 m, 북쪽 m) */
export function toLocal(origin: LatLng, p: LatLng): [number, number] {
  return [
    rad(p.longitude - origin.longitude) * EARTH_M * Math.cos(rad(origin.latitude)),
    rad(p.latitude - origin.latitude) * EARTH_M,
  ];
}

export function distanceM(a: LatLng, b: LatLng): number {
  const [e, n] = toLocal(a, b);
  return Math.hypot(e, n);
}

/** 다각형 안인지(광선 교차). 꼭짓점이 3개 미만이면 false */
export function contains(polygon: LatLng[], p: LatLng): boolean {
  if (polygon.length < 3) return false;
  let inside = false;
  for (let i = 0, j = polygon.length - 1; i < polygon.length; j = i++) {
    const a = polygon[i], b = polygon[j];
    const crosses = a.latitude > p.latitude !== b.latitude > p.latitude;
    if (crosses && p.longitude < ((b.longitude - a.longitude) * (p.latitude - a.latitude)) / (b.latitude - a.latitude) + a.longitude) {
      inside = !inside;
    }
  }
  return inside;
}

/** 넓이(m²) */
export function areaM2(polygon: LatLng[]): number {
  if (polygon.length < 3) return 0;
  const o = polygon[0];
  const pts = polygon.map((p) => toLocal(o, p));
  let s = 0;
  for (let i = 0; i < pts.length; i++) {
    const [x1, y1] = pts[i];
    const [x2, y2] = pts[(i + 1) % pts.length];
    s += x1 * y2 - x2 * y1;
  }
  return Math.abs(s) / 2;
}

export function centroid(polygon: LatLng[]): LatLng {
  const n = polygon.length || 1;
  return {
    latitude: polygon.reduce((s, p) => s + p.latitude, 0) / n,
    longitude: polygon.reduce((s, p) => s + p.longitude, 0) / n,
  };
}

/** 두 선분이 끝점이 아닌 곳에서 만나는지 */
function segmentsCross(a: [number, number], b: [number, number], c: [number, number], d: [number, number]): boolean {
  const cross = (o: [number, number], p: [number, number], q: [number, number]) => (p[0] - o[0]) * (q[1] - o[1]) - (p[1] - o[1]) * (q[0] - o[0]);
  const d1 = cross(c, d, a), d2 = cross(c, d, b), d3 = cross(a, b, c), d4 = cross(a, b, d);
  return d1 * d2 < 0 && d3 * d4 < 0;
}

/** 테두리가 스스로 꼬였는지. 꼬인 다각형은 안/밖 판정이 틀린다. */
export function selfIntersects(polygon: LatLng[]): boolean {
  if (polygon.length < 4) return false;
  const o = polygon[0];
  const pts = polygon.map((p) => toLocal(o, p));
  const n = pts.length;
  for (let i = 0; i < n; i++) {
    for (let j = i + 1; j < n; j++) {
      if (Math.abs(i - j) <= 1 || (i === 0 && j === n - 1)) continue;
      if (segmentsCross(pts[i], pts[(i + 1) % n], pts[j], pts[(j + 1) % n])) return true;
    }
  }
  return false;
}

/** 서버 메모 형식은 시계 방향. 화면에서 그린 순서와 관계없이 맞춘다. */
export function clockwise(polygon: LatLng[]): LatLng[] {
  if (polygon.length < 3) return polygon;
  const o = polygon[0];
  const pts = polygon.map((p) => toLocal(o, p));
  let s = 0;
  for (let i = 0; i < pts.length; i++) {
    const [x1, y1] = pts[i];
    const [x2, y2] = pts[(i + 1) % pts.length];
    s += x1 * y2 - x2 * y1;
  }
  return s > 0 ? [...polygon].reverse() : polygon;
}
