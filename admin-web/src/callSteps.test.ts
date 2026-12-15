import { describe, expect, it } from 'vitest';
import { callSteps, zoneRequestTitle } from './callSteps';
import type { Incident, Recipient } from './types';

const at = (s: number) => new Date(Date.UTC(2026, 11, 10, 3, 0, s)).toISOString();
const person = (name: string, role: Recipient['role'], requested: number, accepted?: number): Recipient => ({
  userId: name,
  name,
  role,
  requestedAt: at(requested),
  sentAt: null,
  receivedAt: null,
  openedAt: null,
  acceptedAt: accepted === undefined ? null : at(accepted),
  declinedAt: null,
});
const incident = (over: Partial<Incident>): Incident => ({
  id: 'c1',
  source: 'abnormal_movement',
  status: 'calling',
  worker: { userId: 'w', name: '작업자' },
  zone: 'A동 2층',
  detectedAt: at(0),
  createdAt: at(0),
  workerDueAt: at(15),
  workerResponse: null,
  workerRespondedAt: null,
  responderId: null,
  arrivedAt: null,
  observation: null,
  observedAt: null,
  resolution: null,
  closedAt: null,
  dialOpenedAt: null,
  peakG: null,
  location: null,
  recipients: [],
  assessment: null,
  ...over,
});

describe('호출 단계', () => {
  it('도움 요청에는 본인 확인 단계가 없다', () => {
    const steps = callSteps(incident({ source: 'manual_help', workerDueAt: null, recipients: [person('최동료', 'zone_peer', 0)] }));
    expect(steps.map((s) => s.key)).toEqual(['detect', 'call', 'accept', 'arrive', 'observe', 'close']);
    expect(steps[0].label).toBe('도움 요청');
    expect(steps[1].label).toBe('가장 가까운 동료 호출');
  });

  it('30초 뒤 호출 확대를 따로 보인다', () => {
    const steps = callSteps(
      incident({
        source: 'manual_help',
        recipients: [person('최동료', 'zone_peer', 0), person('박반장', 'foreman', 30), person('Lee B', 'zone_peer', 30, 31)],
      }),
    );
    const expand = steps.find((s) => s.key === 'expand');
    expect(expand?.at).toBe(at(30));
    expect(expand?.note).toBe('수락이 없어 반장·지정 동료 1명, 주변 동료 1명 더 부름');
    expect(steps.find((s) => s.key === 'call')?.note).toBe('최동료');
  });

  it('위치가 없는 충격 감지는 반장·지정 동료부터 부르고, 확대가 없으면 확대 단계를 숨긴다', () => {
    const steps = callSteps(incident({ recipients: [person('박반장', 'foreman', 15), person('김지정', 'buddy', 15, 20)] }));
    expect(steps.map((s) => s.key)).toEqual(['detect', 'self', 'call', 'accept', 'arrive', 'observe', 'close']);
    expect(steps.find((s) => s.key === 'call')?.label).toBe('반장·지정 동료 호출');
  });

  it('타임라인 문구는 처음 부른 것과 확대를 나눈다', () => {
    expect(zoneRequestTitle({ recipientId: 'x', selection: 'distance' })).toBe('가장 가까운 동료 호출');
    expect(zoneRequestTitle({ recipientIds: ['a', 'b'], area: 'building' })).toBe('호출 확대 · 같은 동과 100m 안 동료 2명');
    expect(zoneRequestTitle({ recipientIds: ['a'], area: 'site' })).toBe('호출 확대 · 현장 전체 동료 1명');
    expect(zoneRequestTitle(undefined)).toBe('주변 동료 호출');
  });
});
