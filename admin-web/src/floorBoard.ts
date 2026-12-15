import { incidentZone, kstDate, matchZone, UNASSIGNED } from './zoneBoard';
import type { Floor, Incident, PressureReading, Risk, SitePlan, Zone } from './types';

/**
 * W-9 동·층 현황판. 동마다 층을 세로로 쌓은 칸에 건수를 센다(건물 옆모습 2D, 3D 아님).
 * 설계: docs/설계-층-추정.md 5장. 앱의 FloorEstimate.kt와 같은 계산을 쓴다.
 *
 * 층을 정하는 순서: 사람이 고른 층 → 기압으로 추정한 층(범위) → 출근 때 고른 작업 구역 글자 → 층 모름.
 * 12/6 결정: 층 높이는 현장마다 다르므로 기본값을 두지 않는다. 기압 추정은 높이(m)가 먼저이고,
 * 관리자가 그 동의 층 높이를 입력했을 때만 층으로 바꿔 칸에 넣는다. 입력하지 않았으면 높이만 보인다.
 * 점수·확률은 만들지 않는다. 작업자 이름과 위치 이력은 쓰지 않는다.
 */

/** 1hPa ≈ 8.3m */
export const HPA_M = 8.3;
/** 한 폰만으로 본 높이의 순간 오차(m) */
const SENSOR_M = 0.5;
/** 기준값을 맞춘 뒤 날씨·기압계 흐름으로 늘어나는 오차(m/시간). 한 폰만으로는 지워지지 않는다. */
const DRIFT_M_PER_H = 3;
/** 범위가 이보다 넓으면(층 수 차이) 층을 말하지 않는다 */
const MAX_SPAN = 2;
/** 높이 범위의 폭이 이보다 넓으면(m) 높이를 말하지 않는다. 앱 FloorEstimate.MAX_SPAN_M과 같은 값(실측 전 가정값) */
const MAX_SPAN_M = 12;
/** 기준값을 읽을 때 폰은 지상(1층)에서 주머니·손에 있어 바닥보다 약 1m 위다. 앱 FloorEstimate.BASELINE_PHONE_M과 같은 값(실측 전 가정값) */
const BASELINE_PHONE_M = 1;
/** 폰은 바닥 위에 있지 슬래브 바로 아래에 있는 일은 드물어, 어느 층 바닥 아래 이만큼(m)까지는 그 층으로 본다. 앱 FloorEstimate.SLAB_SLACK_M과 같은 값 */
const SLAB_SLACK_M = 0.5;

/** 1층 바닥에서 본 폰 높이 범위(m). 1m 단위로 바깥쪽으로 맞춘다. */
export type HeightRange = { fromM: number; toM: number };

/** 층 정보의 출처. 사람이 고른 층과 시스템 추정을 섞지 않는다. */
export type FloorBasis = 'person' | 'system' | 'work_zone';
export type FloorFix = { from: Floor; to: Floor; basis: FloorBasis } | null;

/** 1층 바닥이 0m. 0 아래는 지하(-1 = 지하 1층). 0층은 없다. */
export function floorAt(heightM: number, floorM: number): Floor {
  const i = Math.floor(heightM / floorM);
  return i >= 0 ? i + 1 : i;
}

/** 두 층 사이 층 수(0층 없음) */
export function span(from: Floor, to: Floor) {
  return to - from - (from < 0 && to > 0 ? 1 : 0);
}

export function floorLabel(f: Floor) {
  return f < 0 ? `지하 ${-f}층` : `${f}층`;
}

export function rangeLabel(from: Floor, to: Floor) {
  if (from === to) return floorLabel(from);
  return from > 0 ? `${from}~${to}층` : `${floorLabel(from)}~${floorLabel(to)}`;
}

/** "102동 4층 동측", "지하 2층", "B1 램프", "옥상" → 층. 옥상은 그 동의 맨 위층. 못 읽으면 null */
export function parseFloor(text: string | null | undefined, top?: number): Floor | null {
  if (!text) return null;
  const t = text.replace(/\s+/g, '');
  const under = t.match(/지하(\d+)층/) ?? t.match(/(?:^|[^A-Za-z])B(\d+)/i);
  if (under) return -Number(under[1]) || null;
  const above = t.match(/(\d+)층/);
  if (above) return Number(above[1]) || null;
  if (t.includes('옥상') && top) return top;
  return null;
}

/** 한 폰의 기압으로 본 높이 가운데 값과 ± 오차(m). 기준값을 맞춘 뒤 시간이 지날수록 오차가 커진다. */
function rawHeight(p: PressureReading, at: string): { center: number; error: number } | null {
  if (![p.nowHpa, p.baselineHpa].every((v) => Number.isFinite(v) && v > 300 && v < 1100)) return null;
  const hours = Math.abs(new Date(at).getTime() - new Date(p.baselineAt).getTime()) / 3_600_000;
  if (!Number.isFinite(hours)) return null;
  return { center: (p.baselineHpa - p.nowHpa) * HPA_M + BASELINE_PHONE_M, error: SENSOR_M + DRIFT_M_PER_H * hours };
}

/** 경보가 울리던 자리의 폰 높이 범위(m). 범위 폭이 너무 넓으면 null */
export function estimateHeight(p: PressureReading, at: string): HeightRange | null {
  const h = rawHeight(p, at);
  if (!h || 2 * h.error > MAX_SPAN_M) return null;
  // 기압을 높이로 바꿀 때 생기는 소수 끝자리(7.9999m) 때문에 한 칸 넓어지지 않게 1cm 단위로 먼저 맞춘다.
  const cm = (m: number) => Math.round(m * 100) / 100;
  return { fromM: Math.floor(cm(h.center - h.error)), toM: Math.ceil(cm(h.center + h.error)) };
}

/** 예: "1층 바닥에서 약 5~10m 위", "1층 바닥에서 약 1m 아래~7m 위". 위·아래에 걸친 범위는 감추지 않는다. */
export function heightLabel(h: HeightRange) {
  const r = (a: number, b: number) => (a === b ? `${a}` : `${a}~${b}`);
  if (h.fromM >= 0) return `1층 바닥에서 약 ${r(h.fromM, h.toM)}m 위`;
  if (h.toM <= 0) return `1층 바닥에서 약 ${r(-h.toM, -h.fromM)}m 아래`;
  return `1층 바닥에서 약 ${-h.fromM}m 아래~${h.toM}m 위`;
}

/**
 * 한 폰의 기압으로 본 층 범위. 관리자가 그 동의 층 높이(zone.floorHeightM)를 입력했을 때만 층으로 바꾼다.
 * 그 동의 층 수를 정했으면 그 밖의 층은 잘라 낸다(지하가 없는 동에 "지하 1층"을 말하지 않는다).
 * 층 높이가 없거나, 시간이 지나 범위가 너무 넓거나, 범위가 통째로 동 밖이면 null
 */
export function estimateFloors(p: PressureReading, at: string, zone?: Pick<Zone, 'floorHeightM' | 'floorsAbove' | 'floorsBelow'>): { from: Floor; to: Floor } | null {
  const floorM = zone?.floorHeightM;
  if (!floorM || !(floorM > 0)) return null;
  const h = rawHeight(p, at);
  if (!h) return null;
  let from = floorAt(h.center - h.error + SLAB_SLACK_M, floorM);
  let to = floorAt(h.center + h.error + SLAB_SLACK_M, floorM);
  if (zone.floorsAbove) {
    to = Math.min(to, zone.floorsAbove);
    from = Math.max(from, zone.floorsBelow ? -zone.floorsBelow : 1);
  }
  if (from > to) return null;
  return span(from, to) <= MAX_SPAN ? { from, to } : null;
}

function top(zone: Zone | undefined) {
  return zone?.floorsAbove;
}

export function riskFloor(r: Risk, zone?: Zone): FloorFix {
  const f = r.floor ?? parseFloor(r.zone, top(zone));
  return f ? { from: f, to: f, basis: 'person' } : null;
}

export function incidentFloor(i: Incident, zone?: Zone): FloorFix {
  if (i.confirmedFloor) return { from: i.confirmedFloor, to: i.confirmedFloor, basis: 'person' };
  // 층 높이를 입력한 동만 층으로 바꾼다. 높이(incidentHeight)는 화면이 따로 먼저 보인다.
  const est = i.pressure && incidentHeight(i) ? estimateFloors(i.pressure, i.detectedAt, zone) : null;
  if (est) return { ...est, basis: 'system' };
  // 작업자가 출근 때 고른 구역 글자. 사고 순간의 층이 아닐 수 있다.
  const f = parseFloor(i.zone, top(zone));
  return f ? { from: f, to: f, basis: 'work_zone' } : null;
}

/** 사고 폰이 보낸 기압으로 본 높이(시스템 추정). 층 높이와 상관없이 늘 이것을 먼저 보인다. */
export function incidentHeight(i: Incident): HeightRange | null {
  return i.pressure ? estimateHeight(i.pressure, i.detectedAt) : null;
}

export type Period = 'today' | '7d' | '30d';
export const PERIOD_LABEL: Record<Period, string> = { today: '오늘', '7d': '최근 7일', '30d': '최근 30일' };

export function since(period: Period, now: number): number {
  if (period === 'today') return new Date(`${kstDate(new Date(now).toISOString())}T00:00:00+09:00`).getTime();
  return now - (period === '7d' ? 7 : 30) * 86_400_000;
}

export type Entry<T> = { item: T; fix: FloorFix };

export type Cell = {
  floor: Floor;
  /** 미조치 위험 신고(재확인 대기 제외). 기간과 무관하게 지금 열린 것 */
  open: Entry<Risk>[];
  /** 조치했고 재확인 대기 */
  recheck: Entry<Risk>[];
  /** 기간 안 충격 감지 */
  impacts: Entry<Incident>[];
  /** 충격 감지가 몇 명에게서 났는지(이름 없이) */
  people: number;
  /** 충격 감지가 며칠에 걸쳐 났는지 */
  days: number;
  /** 서로 다른 2명 이상, 2일 이상에서 반복. 1~2건은 우연일 수 있어 강조하지 않는다. */
  repeated: boolean;
  /** 지금 진행 중인 호출 */
  calls: Entry<Incident>[];
  /** 가장 오래된 미조치 신고의 시각 */
  oldestOpenAt: string | null;
  /** 0 없음, 1 2시간 안, 2 하루 안, 3 하루 넘음 */
  level: 0 | 1 | 2 | 3;
};

/** 층 범위로만 추정된 기록. 한 칸에 몰아 세지 않고 괄호로 그린다. */
export type Bracket = { from: Floor; to: Floor; impacts: Incident[]; calls: Incident[] };

export type Column = {
  name: string;
  zone: Zone | null;
  /** 위에서 아래 순서 */
  floors: Floor[];
  /** 층 수를 관리자가 정했는지. 안 정했으면 기록에 나온 층만 그린다 */
  configured: boolean;
  cells: Map<Floor, Cell>;
  brackets: Bracket[];
  /** 층 모름(또는 정한 층 수 밖) */
  unknown: Cell;
};

const emptyCell = (floor: Floor): Cell => ({ floor, open: [], recheck: [], impacts: [], people: 0, days: 0, repeated: false, calls: [], oldestOpenAt: null, level: 0 });

export function ageLevel(oldestIso: string | null, now: number): Cell['level'] {
  if (!oldestIso) return 0;
  const h = (now - new Date(oldestIso).getTime()) / 3_600_000;
  return h < 2 ? 1 : h < 24 ? 2 : 3;
}

function configuredFloors(z: Zone | undefined): Floor[] | null {
  if (!z || !z.floorsAbove) return null;
  const out: Floor[] = [];
  for (let f = z.floorsAbove; f >= 1; f--) out.push(f);
  for (let f = -1; f >= -(z.floorsBelow ?? 0); f--) out.push(f);
  return out;
}

export function floorBoard(plan: SitePlan, incidents: Incident[], risks: Risk[], period: Period, now: number): { columns: Column[]; axis: Floor[] } {
  const names = plan.zones.map((z) => z.name);
  const zoneOf = (n: string) => plan.zones.find((z) => z.name === n);
  const from = since(period, now);
  type Raw = { risks: Entry<Risk>[]; impacts: Entry<Incident>[]; calls: Entry<Incident>[] };
  const raw = new Map<string, Raw>();
  const bucket = (n: string) => {
    let r = raw.get(n);
    if (!r) raw.set(n, (r = { risks: [], impacts: [], calls: [] }));
    return r;
  };
  names.forEach(bucket);

  for (const k of risks) {
    if (k.status === 'resolved') continue;
    const n = matchZone(k.zone, names) ?? UNASSIGNED;
    bucket(n).risks.push({ item: k, fix: riskFloor(k, zoneOf(n)) });
  }
  for (const i of incidents) {
    const n = incidentZone(i, plan) ?? UNASSIGNED;
    const fix = incidentFloor(i, zoneOf(n));
    if (i.status !== 'closed') bucket(n).calls.push({ item: i, fix });
    if (i.source === 'abnormal_movement' && new Date(i.detectedAt).getTime() >= from) bucket(n).impacts.push({ item: i, fix });
  }

  const columns: Column[] = [];
  for (const [name, r] of raw) {
    const zone = zoneOf(name) ?? null;
    if (name === UNASSIGNED && !r.risks.length && !r.impacts.length && !r.calls.length) continue;
    const set = configuredFloors(zone ?? undefined);
    const seen = new Set<Floor>();
    [...r.risks, ...r.impacts, ...r.calls].forEach((e) => e.fix && e.fix.from === e.fix.to && seen.add(e.fix.from));
    const floors = set ?? [...seen, 1].filter((f, i, a) => a.indexOf(f) === i).sort((a, b) => b - a);
    const cells = new Map<Floor, Cell>(floors.map((f) => [f, emptyCell(f)]));
    const unknown = emptyCell(0);
    const brackets = new Map<string, Bracket>();
    const place = <T,>(e: Entry<T>, push: (c: Cell) => void, toBracket?: (b: Bracket) => void) => {
      if (e.fix && e.fix.from === e.fix.to && cells.has(e.fix.from)) return push(cells.get(e.fix.from)!);
      if (e.fix && e.fix.from !== e.fix.to && toBracket && floors.includes(e.fix.from) && floors.includes(e.fix.to)) {
        const key = `${e.fix.from}:${e.fix.to}`;
        if (!brackets.has(key)) brackets.set(key, { from: e.fix.from, to: e.fix.to, impacts: [], calls: [] });
        return toBracket(brackets.get(key)!);
      }
      push(unknown);
    };
    for (const e of r.risks) place(e, (c) => (e.item.status === 'open' ? c.open : c.recheck).push(e));
    for (const e of r.impacts) place(e, (c) => c.impacts.push(e), (b) => b.impacts.push(e.item));
    for (const e of r.calls) place(e, (c) => c.calls.push(e), (b) => b.calls.push(e.item));
    for (const c of [...cells.values(), unknown]) {
      c.people = new Set(c.impacts.map((e) => e.item.worker.userId)).size;
      c.days = new Set(c.impacts.map((e) => kstDate(e.item.detectedAt))).size;
      c.repeated = c.people >= 2 && c.days >= 2;
      c.oldestOpenAt = c.open.map((e) => e.item.createdAt).sort()[0] ?? null;
      c.level = ageLevel(c.oldestOpenAt, now);
    }
    columns.push({ name, zone, floors, configured: !!set, cells, brackets: [...brackets.values()], unknown });
  }
  const axis = [...new Set(columns.flatMap((c) => c.floors))].sort((a, b) => b - a);
  return { columns, axis };
}
