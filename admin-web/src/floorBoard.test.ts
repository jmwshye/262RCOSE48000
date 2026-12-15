import { describe, expect, it } from 'vitest';
import { ageLevel, estimateFloors, estimateHeight, floorAt, floorBoard, heightLabel, incidentFloor, incidentHeight, parseFloor, rangeLabel, span } from './floorBoard';
import type { Incident, Risk, SitePlan } from './types';

const sq = (lat: number, lng: number, d = 0.001) => [
  { latitude: lat, longitude: lng },
  { latitude: lat, longitude: lng + d },
  { latitude: lat + d, longitude: lng + d },
  { latitude: lat + d, longitude: lng },
];
const NOW = new Date('2026-12-03T06:00:00Z').getTime(); // 한국 15:00
const ago = (h: number) => new Date(NOW - h * 3_600_000).toISOString();

const plan: SitePlan = {
  boundary: [],
  zones: [
    { id: 'a', name: '101동', polygon: sq(37, 127), floorsAbove: 5, floorsBelow: 1 },
    { id: 'b', name: '102동', polygon: sq(37.002, 127) },
  ],
  updatedAt: null,
};

const risk = (id: string, zone: string, hoursAgo: number, status: Risk['status'] = 'open', extra: Partial<Risk> = {}): Risk => ({
  id, title: id, category: 'fall', zone, status, anonymous: false, reporterName: null, note: null, createdAt: ago(hoursAgo),
  fixedAt: null, verifiedAt: null, assigneeId: null, assigneeName: null, requestedAt: null, fixerName: null, verifierName: null,
  hasBeforePhoto: true, hasAfterPhoto: false, ...extra,
});
const incident = (id: string, user: string, zone: string, hoursAgo: number, extra: Partial<Incident> = {}): Incident => ({
  id, source: 'abnormal_movement', status: 'closed', worker: { userId: user, name: '가명' }, zone, detectedAt: ago(hoursAgo), createdAt: ago(hoursAgo),
  workerDueAt: null, workerResponse: 'okay', workerRespondedAt: null, responderId: null, arrivedAt: null, observation: null, observedAt: null,
  resolution: 'false_alarm', closedAt: ago(hoursAgo), dialOpenedAt: null, peakG: 4, location: null, recipients: [], assessment: null, ...extra,
});

describe('층 읽기', () => {
  it('구역 글자에서 층을 읽는다', () => {
    expect(parseFloor('102동 4층 동측')).toBe(4);
    expect(parseFloor('지하 2층 램프')).toBe(-2);
    expect(parseFloor('B1 주차장')).toBe(-1);
    expect(parseFloor('102동 옥상', 15)).toBe(15);
    expect(parseFloor('102동 옥상')).toBeNull();
    expect(parseFloor('101동 계단')).toBeNull();
    expect(parseFloor('101동')).toBeNull(); // '101'을 층으로 읽지 않는다
  });
  it('0층이 없는 번호', () => {
    expect(floorAt(0, 3)).toBe(1);
    expect(floorAt(2.9, 3)).toBe(1);
    expect(floorAt(-0.1, 3)).toBe(-1);
    expect(span(-1, 2)).toBe(2);
    expect(rangeLabel(3, 5)).toBe('3~5층');
    expect(rangeLabel(-1, 1)).toBe('지하 1층~1층');
  });
});

describe('기압 높이·층 추정', () => {
  // 기준값은 1층에서 폰을 들고(바닥에서 1m) 맞췄다. 사고 폰은 기준값보다 8.5m 위 → 1층 바닥에서 9.5m.
  const p = { baselineHpa: 1012, nowHpa: 1012 - 8.5 / 8.3, baselineAt: ago(1) };
  const at = new Date(NOW - 10 * 60_000).toISOString();
  it('높이가 먼저다. 기준값을 맞춘 지 얼마 안 됐으면 범위로 말한다', () => {
    // 50분 뒤: 9.5m ± (0.5 + 3×0.83)m → 6.5~12.5m → 바깥쪽 1m 단위 6~13m
    expect(estimateHeight(p, at)).toEqual({ fromM: 6, toM: 13 });
    expect(heightLabel({ fromM: 6, toM: 13 })).toBe('1층 바닥에서 약 6~13m 위');
    expect(heightLabel({ fromM: -5, toM: -3 })).toBe('1층 바닥에서 약 3~5m 아래');
    // 위·아래에 걸치면 한쪽을 감추지 않는다
    expect(heightLabel({ fromM: -2, toM: 4 })).toBe('1층 바닥에서 약 2m 아래~4m 위');
  });
  it('층 높이를 입력하지 않으면 층으로 바꾸지 않는다(기본값 없음)', () => {
    expect(estimateFloors(p, at)).toBeNull();
    expect(estimateFloors(p, at, {})).toBeNull();
    expect(estimateFloors(p, at, { floorHeightM: 3 })).toEqual({ from: 3, to: 5 });
    // 층 높이가 4m인 동은 같은 높이라도 2~4층
    expect(estimateFloors(p, at, { floorHeightM: 4 })).toEqual({ from: 2, to: 4 });
  });
  it('1층 바닥에 떨어진 폰은 지하로 말하지 않고, 동 밖의 층은 잘라 낸다', () => {
    // 기준값 6분 뒤, 들고 있던 높이(1m)에서 바닥으로: 0m ± 0.8m
    const ground = { baselineHpa: 1012, nowHpa: 1012 + 1 / 8.3, baselineAt: new Date(NOW - 16 * 60_000).toISOString() };
    expect(estimateFloors(ground, at, { floorHeightM: 3 })).toEqual({ from: -1, to: 1 });
    expect(estimateFloors(ground, at, { floorHeightM: 3, floorsAbove: 10 })).toEqual({ from: 1, to: 1 }); // 지하 없음
    expect(estimateFloors(ground, at, { floorHeightM: 3, floorsAbove: 10, floorsBelow: 2 })).toEqual({ from: -1, to: 1 });
    // 범위가 통째로 맨 위층 위면 말하지 않는다
    expect(estimateFloors(p, at, { floorHeightM: 3, floorsAbove: 2 })).toBeNull();
  });
  it('오래 지나면 범위가 넓어져 높이도 층도 말하지 않는다', () => {
    const late = new Date(NOW + 2 * 3_600_000).toISOString();
    expect(estimateHeight(p, late)).toBeNull();
    expect(estimateFloors(p, late, { floorHeightM: 3 })).toBeNull();
  });
  it('사람이 고른 층이 먼저고, 기압 층은 층 높이를 입력한 동에서만', () => {
    const i = incident('x', 'u1', '101동 2층', 1, { confirmedFloor: 4, pressure: p });
    const zone = { id: 'z', name: '101동', polygon: [], floorsAbove: 10, floorHeightM: 3 };
    expect(incidentFloor(i, zone)).toEqual({ from: 4, to: 4, basis: 'person' });
    expect(incidentFloor({ ...i, confirmedFloor: null }, zone)?.basis).toBe('system');
    // 층 높이가 없으면 기압으로 층을 정하지 않고 출근 구역 글자로, 높이는 따로 보인다
    expect(incidentFloor({ ...i, confirmedFloor: null }, { ...zone, floorHeightM: undefined })).toEqual({ from: 2, to: 2, basis: 'work_zone' });
    expect(incidentHeight({ ...i, confirmedFloor: null })).not.toBeNull();
    expect(incidentFloor({ ...i, confirmedFloor: null, pressure: null }, zone)).toEqual({ from: 2, to: 2, basis: 'work_zone' });
  });
});

describe('동·층 현황판', () => {
  const risks = [
    risk('r-old', '101동 3층 계단', 30),
    risk('r-new', '101동 3층', 1),
    risk('r-fixed', '101동 3층', 5, 'awaiting_recheck'),
    risk('r-done', '101동 3층', 5, 'resolved'),
    risk('r-nofloor', '101동 계단', 2),
    risk('r-pick', '102동', 3, 'open', { floor: 7 }),
  ];
  const p = { baselineHpa: 1012, nowHpa: 1012 - 8 / 8.3, baselineAt: ago(1.5) };
  const incidents = [
    incident('i1', 'u1', '101동 3층', 2),
    incident('i2', 'u2', '101동 3층', 30),
    incident('i3', 'u1', '101동 3층', 50),
    incident('i-old', 'u3', '101동 3층', 24 * 9),
    incident('i-range', 'u4', '101동', 1, { pressure: p, status: 'responding' }),
  ];

  it('미조치 위험과 충격 감지를 층 칸에 센다', () => {
    const { columns, axis } = floorBoard(plan, incidents, risks, '7d', NOW);
    const a = columns.find((c) => c.name === '101동')!;
    expect(a.configured).toBe(true);
    expect(a.floors).toEqual([5, 4, 3, 2, 1, -1]);
    const c3 = a.cells.get(3)!;
    expect(c3.open.map((e) => e.item.id).sort()).toEqual(['r-new', 'r-old']);
    expect(c3.recheck.map((e) => e.item.id)).toEqual(['r-fixed']);
    expect(c3.level).toBe(3); // 가장 오래된 미조치가 하루 넘음
    expect(c3.impacts.length).toBe(3); // 9일 전은 7일 밖
    expect(c3.people).toBe(2);
    expect(c3.days).toBe(3);
    expect(c3.repeated).toBe(true); // 2명, 3일
    const today = floorBoard(plan, incidents, risks, 'today', NOW).columns.find((c) => c.name === '101동')!.cells.get(3)!;
    expect(today.repeated).toBe(false); // 오늘 1건뿐
    expect(a.unknown.open.map((e) => e.item.id)).toEqual(['r-nofloor']);
    expect(axis[0]).toBe(7); // 102동에 사람이 고른 7층
  });

  it('층 높이를 입력한 동은 기압 범위 추정을 한 칸에 몰지 않고 괄호로 둔다', () => {
    const withHeight = { ...plan, zones: plan.zones.map((z) => (z.name === '101동' ? { ...z, floorHeightM: 3 } : z)) };
    const a = floorBoard(withHeight, incidents, risks, 'today', NOW).columns.find((c) => c.name === '101동')!;
    // 기준값 30분 뒤: 1층 바닥에서 9m(기준값보다 8m + 들고 있던 1m) ± 2m → 7~11m → 층 높이 3m로 3~4층
    expect(a.brackets).toEqual([{ from: 3, to: 4, impacts: [incidents[4]], calls: [incidents[4]] }]);
    expect(a.cells.get(3)!.impacts.map((e) => e.item.id)).toEqual(['i1']); // 오늘만
  });

  it('층 높이를 입력하지 않은 동은 기압으로 층을 정하지 않는다(높이는 목록에서 따로 보임)', () => {
    const a = floorBoard(plan, incidents, risks, 'today', NOW).columns.find((c) => c.name === '101동')!;
    expect(a.brackets).toEqual([]);
    expect(a.unknown.impacts.map((e) => e.item.id)).toEqual(['i-range']);
  });

  it('층 수를 안 정한 동은 기록에 나온 층만 그린다', () => {
    const b = floorBoard(plan, incidents, risks, 'today', NOW).columns.find((c) => c.name === '102동')!;
    expect(b.configured).toBe(false);
    expect(b.floors).toEqual([7, 1]);
  });

  it('미조치가 얼마나 오래됐는지', () => {
    expect(ageLevel(null, NOW)).toBe(0);
    expect(ageLevel(ago(1), NOW)).toBe(1);
    expect(ageLevel(ago(5), NOW)).toBe(2);
    expect(ageLevel(ago(25), NOW)).toBe(3);
  });
});
