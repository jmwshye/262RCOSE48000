import { describe, expect, it } from 'vitest';
import { demoAssignRisk, demoSetBuddy, demoSnapshot } from './data/demo';

// 시연 동작은 서버(workflow.service reassign, risks.service requestFix)와 같은 규칙을 따른다.
describe('시연 동료 재배정', () => {
  const buddyOf = (id: string) => demoSnapshot().workers.find((w) => w.userId === id)!.buddyUserId;

  it('두 사람을 서로 짝짓고 원래 짝은 반장에게 넘긴다', () => {
    // u0↔u1, u6↔u7 에서 u0과 u6을 짝지으면 u1·u7은 반장(u4)이 확인
    demoSetBuddy('u0', 'u6');
    expect(buddyOf('u0')).toBe('u6');
    expect(buddyOf('u6')).toBe('u0');
    expect(buddyOf('u1')).toBe('u4');
    expect(buddyOf('u7')).toBe('u4');
  });
  it('새 짝과는 교차 확인을 다시 한다', () => {
    const w = demoSnapshot().workers;
    expect(w.find((x) => x.userId === 'u0')!.peerStatus).toBe('pending');
    expect(w.find((x) => x.userId === 'u1')!.peerStatus).toBe('pending');
  });
  it('자기 자신, 퇴근한 사람, 반장 본인은 막는다', () => {
    expect(() => demoSetBuddy('u2', 'u2')).toThrow('다른 동료');
    expect(() => demoSetBuddy('u2', 'u13')).toThrow('출근해 있는');
    expect(() => demoSetBuddy('u4', 'u2')).toThrow('반장');
  });
});

describe('시연 위험 담당 지정', () => {
  it('미조치 신고에 담당과 요청 시각을 남긴다', () => {
    demoAssignRisk('r2', 'u12');
    const r = demoSnapshot().risks.find((x) => x.id === 'r2')!;
    expect(r.assigneeName).toBe('배성우');
    expect(r.requestedAt).not.toBeNull();
  });
  it('재확인 대기나 완료된 신고는 막는다', () => {
    expect(() => demoAssignRisk('r3', 'u0')).toThrow('미조치');
  });
  it('위험 기록에는 사람 이름을 붙이지 않는다', () => {
    const e = demoSnapshot().timeline.find((x) => x.title.startsWith('위험 조치 요청'))!;
    expect(e.title + e.detail).not.toContain('배성우');
  });
});
