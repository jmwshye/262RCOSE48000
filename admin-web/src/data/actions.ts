// 관리자 화면의 쓰기 동작. 서버가 권한·상태를 다시 확인하고, 화면은 끝나면(실패해도) 다시 읽는다.
import { demoAssignRisk, demoSetBuddy } from './demo';
import { ApiError, liveAssignRisk, liveRetryCall, liveSetBuddy } from './live';
import type { Source } from './store';

export type Act = {
  demo: boolean;
  retryCall: (incidentId: string) => Promise<void>;
  assignRisk: (riskId: string, assigneeId: string) => Promise<void>;
  setBuddy: (workerId: string, buddyId: string) => Promise<void>;
};

/** 서버 404는 "주소를 찾을 수 없어요"라서 동작마다 알아듣게 바꾼다 */
const NOT_FOUND: Record<string, string> = {
  retry: '호출을 찾지 못했어요.',
  risk: '신고를 찾지 못했거나 담당자가 이 현장 사람이 아니에요.',
  buddy: '두 사람 모두 지금 출근해 있어야 짝지을 수 있어요.',
};

export function actionError(e: unknown, kind: keyof typeof NOT_FOUND) {
  if (e instanceof ApiError) {
    if (e.status === 404) return NOT_FOUND[kind];
    if (e.status === 403) return '반장만 할 수 있어요.';
    return e.message;
  }
  return e instanceof Error ? e.message : String(e);
}

export function makeActions(source: Source, reload: () => void): Act {
  const run = async (demo: () => void, live: () => Promise<unknown>) => {
    try {
      if (source.kind === 'demo') demo();
      else await live();
    } finally {
      reload();
    }
  };
  return {
    demo: source.kind === 'demo',
    retryCall: (id) =>
      run(
        () => {
          throw new Error('시연 데이터에는 응답 없는 호출이 없어요.');
        },
        () => liveRetryCall(source as Extract<Source, { kind: 'live' }>, id),
      ),
    assignRisk: (riskId, assigneeId) =>
      run(
        () => demoAssignRisk(riskId, assigneeId),
        () => liveAssignRisk(source as Extract<Source, { kind: 'live' }>, riskId, assigneeId),
      ),
    setBuddy: (workerId, buddyId) =>
      run(
        () => demoSetBuddy(workerId, buddyId),
        () => liveSetBuddy(source as Extract<Source, { kind: 'live' }>, workerId, buddyId),
      ),
  };
}
