import { contains } from './geo';
import type { FallKind, Incident, Risk, SitePlan, Worker } from './types';

export const UNASSIGNED = '구역 미지정';

/** 한국 날짜(YYYY-MM-DD). 서버 근무일 기준과 같다. */
export function kstDate(iso: string): string {
  return new Date(new Date(iso).getTime() + 9 * 3600_000).toISOString().slice(0, 10);
}

/** 글자로 적힌 구역("101동 3층 계단")을 동 이름에 맞춘다. 가장 긴 이름부터 본다. */
export function matchZone(text: string | null | undefined, names: string[]): string | null {
  if (!text) return null;
  // 대소문자는 가리지 않는다('a동'과 'A동'은 같은 동). 서버의 같은 동 판정과 맞춘다.
  const t = text.replace(/\s+/g, '').toUpperCase();
  const sorted = [...names].sort((a, b) => b.length - a.length);
  return sorted.find((n) => t.includes(n.replace(/\s+/g, '').toUpperCase())) ?? null;
}

/**
 * 구역 글자에서 동 이름만 뽑는다("A동 2층" → "A동", "101동 계단" → "101동"). 서버의 같은 동 판정(backend/src/incidents/building.ts)과 같은 규칙.
 * 동이 없는 글자("지하주차장 램프")는 공백을 뺀 전체 글자를 돌려준다.
 */
export function buildingOf(zone: string | null | undefined): string | null {
  const text = (zone ?? '').normalize('NFC').toUpperCase().trim().replace(/\s+/g, ' ');
  if (!text) return null;
  const m = text.match(/(?:^|\s)([0-9A-Z]+|[가-힣]{1,4}) ?동(?=$|\s|[0-9])/);
  return m ? m[1] + '동' : text.replace(/\s/g, '');
}

/** 사고 구역: 사고 때 위치가 동 안에 있으면 그 동, 아니면 적힌 구역 글자 */
export function incidentZone(i: Incident, plan: SitePlan): string | null {
  if (i.location) {
    const hit = plan.zones.find((z) => contains(z.polygon, i.location!));
    if (hit) return hit.name;
  }
  return matchZone(i.zone, plan.zones.map((z) => z.name));
}

export type ImpactCounts = Record<FallKind | 'NONE', number>;

export type ZoneRow = {
  name: string;
  attendedNow: number;
  impactsToday: ImpactCounts;
  impactTotal: number;
  activeCalls: number;
  openRisks: number;
};

const emptyImpacts = (): ImpactCounts => ({ HEIGHT_DROP: 0, PHONE_SEPARATED: 0, ON_BODY: 0, UNKNOWN: 0, NONE: 0 });

/**
 * W-9 동(구역) 현황판. 이름 없이 숫자만 낸다. 작업자 위치 이력은 쓰지 않는다:
 * 출근 인원은 작업자가 고른 구역, 사고는 사고 때 위치 한 점(또는 구역 글자)으로 센다.
 */
export function zoneBoard(plan: SitePlan, workers: Worker[], incidents: Incident[], risks: Risk[], workDate: string): ZoneRow[] {
  // 현장 경계에서 동을 아직 안 그렸으면 작업자가 적은 구역 글자의 동 이름으로 묶는다. 안 그러면 모두 '구역 미지정'이 된다.
  const drawn = plan.zones.map((z) => z.name);
  const names = drawn.length
    ? drawn
    : [...new Set([...workers.map((w) => w.zone), ...incidents.map((i) => i.zone), ...risks.map((k) => k.zone)].map(buildingOf).filter((b): b is string => b !== null && b.endsWith('동')))].sort((a, b) =>
        a.localeCompare(b, 'ko', { numeric: true }),
      );
  const rows = new Map<string, ZoneRow>();
  const row = (name: string) => {
    let r = rows.get(name);
    if (!r) {
      r = { name, attendedNow: 0, impactsToday: emptyImpacts(), impactTotal: 0, activeCalls: 0, openRisks: 0 };
      rows.set(name, r);
    }
    return r;
  };
  names.forEach(row);

  for (const w of workers) {
    if (!w.checkedInAt || w.checkedOutAt) continue;
    row(matchZone(w.zone, names) ?? UNASSIGNED).attendedNow++;
  }
  for (const i of incidents) {
    const name = (drawn.length ? incidentZone(i, plan) : matchZone(i.zone, names)) ?? UNASSIGNED;
    if (i.status !== 'closed') row(name).activeCalls++;
    if (i.source === 'abnormal_movement' && kstDate(i.detectedAt) === workDate) {
      const r = row(name);
      r.impactsToday[i.assessment?.kind ?? 'NONE']++;
      r.impactTotal++;
    }
  }
  for (const k of risks) {
    if (k.status === 'resolved') continue;
    row(matchZone(k.zone, names) ?? UNASSIGNED).openRisks++;
  }

  const out = names.map((n) => rows.get(n)!);
  const rest = rows.get(UNASSIGNED);
  if (rest && (rest.attendedNow || rest.impactTotal || rest.activeCalls || rest.openRisks)) out.push(rest);
  return out;
}
