import { describe, expect, it } from 'vitest';
import { agoLabel, classify, clusterPoints, errorRingM, sortWorkers, type LiveWorker, type ScreenPoint } from './liveLocation';

const NOW = Date.parse('2026-12-17T05:32:10.000Z');
const ago = (s: number) => new Date(NOW - s * 1000).toISOString();
// 한 변 100 m 정사각형 경계(남서 모서리 37.5, 127)
const DLAT = 100 / 111_195;
const DLNG = DLAT / Math.cos((37.5 * Math.PI) / 180);
const boundary = [
  { latitude: 37.5, longitude: 127 },
  { latitude: 37.5, longitude: 127 + DLNG },
  { latitude: 37.5 + DLAT, longitude: 127 + DLNG },
  { latitude: 37.5 + DLAT, longitude: 127 },
];
const inside = { latitude: 37.5 + DLAT / 2, longitude: 127 + DLNG / 2 };
const outside20 = { latitude: 37.5 + DLAT / 2, longitude: 127 + DLNG * 1.2 };

function worker(o: { age?: number; acc?: number; at?: { latitude: number; longitude: number } | null; state?: 'carried' | 'not_carried'; device?: boolean; role?: 'subject' | 'responder' } = {}): LiveWorker {
  const age = o.age ?? 25;
  return {
    userId: 'u', name: '김하늘', occupation: '철근', attendanceId: 'a', checkedInAt: ago(3600), zone: 'A동 3층',
    device: o.device === false ? null : { state: o.state ?? 'carried', observedAt: ago(age), receivedAt: ago(age) },
    location: o.at === null ? null : { ...(o.at ?? inside), accuracyM: o.acc ?? 8, capturedAt: ago(age) },
    call: o.role ? { incidentId: 'i', role: o.role } : null,
  };
}
const state = (w: LiveWorker) => classify(w, NOW, boundary);

describe('classify', () => {
  it('1 최신, 오차 원 없음', () => {
    const w = worker();
    expect(state(w)).toBe('fresh');
    expect(errorRingM('fresh', w)).toBeNull();
  });
  it('2·3 나이 경계: 119/120초, 299/300초', () => {
    expect(state(worker({ age: 119 }))).toBe('fresh');
    expect(state(worker({ age: 120 }))).toBe('stale');
    expect(state(worker({ age: 299 }))).toBe('stale');
    expect(state(worker({ age: 300, at: null }))).toBe('lost');
  });
  it('4 보고 없음은 끊김', () => expect(state(worker({ device: false, at: null }))).toBe('lost'));
  it('5 휴대 안 함', () => expect(state(worker({ state: 'not_carried', age: 40, at: null }))).toBe('not_carried'));
  it('6 휴대 중인데 위치 없음', () => expect(state(worker({ age: 40, at: null }))).toBe('no_location'));
  it('7 오차 45 m는 원, 101 m는 불확실', () => {
    const w = worker({ acc: 45 });
    expect(state(w)).toBe('fresh');
    expect(errorRingM('fresh', w)).toBe(45);
    expect(state(worker({ acc: 101 }))).toBe('uncertain');
  });
  it('8 경계 밖 20 m: 오차 10 m면 밖, 35 m면 안으로 본다', () => {
    expect(state(worker({ at: outside20, acc: 10 }))).toBe('outside');
    const w = worker({ at: outside20, acc: 35 });
    expect(state(w)).toBe('fresh');
    expect(errorRingM('fresh', w)).toBe(35);
  });
  it('9 호출 대상은 위치가 오래돼도 호출 중', () => {
    expect(state(worker({ role: 'subject', age: 200 }))).toBe('calling');
    expect(state(worker({ role: 'subject', at: null }))).toBe('calling');
  });
  it('10 가는 중은 경계 밖보다 앞선다', () => expect(state(worker({ role: 'responder', at: outside20 }))).toBe('responding'));
  it('경계가 없으면 경계 밖을 판단하지 않는다', () => expect(classify(worker({ at: outside20 }), NOW, [])).toBe('fresh'));
});

describe('clusterPoints', () => {
  const p = (x: number, y: number, st: ScreenPoint['state'] = 'fresh', name = String(x)): ScreenPoint => ({ id: name, x, y, state: st, name });
  it('11 24px 안의 세 점은 하나로', () => expect(clusterPoints([p(0, 0), p(10, 0), p(23, 0)]).map((g) => g.members.length)).toEqual([3]));
  it('12 24px는 묶지 않는다', () => expect(clusterPoints([p(0, 0), p(24, 0)])).toHaveLength(2));
  it('13 호출 대상은 따로', () => expect(clusterPoints([p(0, 0, 'calling'), p(5, 0)])).toHaveLength(2));
  it('14 경계 밖은 경계 밖끼리만', () => expect(clusterPoints([p(0, 0, 'outside'), p(5, 0)])).toHaveLength(2));
});

describe('agoLabel·정렬', () => {
  it('표기', () => expect([9, 25, 185, 3700].map(agoLabel)).toEqual(['방금', '20초 전', '3분 전', '1시간 넘음']));
  it('상태 순위, 같은 상태는 이름순', () => {
    const rows = [
      { state: 'fresh' as const, w: { ...worker(), name: '박도윤' } },
      { state: 'lost' as const, w: { ...worker(), name: '이서준' } },
      { state: 'fresh' as const, w: { ...worker(), name: '김하늘' } },
      { state: 'calling' as const, w: { ...worker(), name: '최유나' } },
    ];
    expect(sortWorkers(rows).map((r) => r.w.name)).toEqual(['최유나', '이서준', '김하늘', '박도윤']);
  });
});
