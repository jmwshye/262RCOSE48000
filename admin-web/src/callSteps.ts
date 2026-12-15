import { OBS_LABEL } from './data/demo';
import { RESOLUTION_LABEL } from './format';
import type { Incident } from './types';

export type CallStep = { key: string; label: string; at: string | null; note?: string; basis?: string };

/** 같은 때 부른 사람으로 묶는 간격. 서버는 한 번에 부른 사람을 같은 트랜잭션에서 부른다. */
const sameWaveMs = 5000;

/**
 * 호출은 두 번에 나눠 간다(12/10 규칙).
 * 처음: 위치가 있으면 가장 가까운 동료 한 명, 없으면 반장·지정 동료.
 * 30초 안에 수락이 없으면: 반장·지정 동료와 호출 구역(같은 동 + 100m 안, 동이 없으면 현장 전체) 동료를 한꺼번에.
 */
export function callWaves(i: Incident) {
  const called = i.recipients
    .filter((r) => r.requestedAt)
    .sort((a, b) => a.requestedAt!.localeCompare(b.requestedAt!));
  if (!called.length) return { first: [], later: [] };
  const start = Date.parse(called[0].requestedAt!);
  const first = called.filter((r) => Date.parse(r.requestedAt!) - start < sameWaveMs);
  const later = called.filter((r) => Date.parse(r.requestedAt!) - start >= sameWaveMs);
  return { first, later };
}

/** 감지부터 종료까지 단계. 아직 오지 않은 단계는 비워 둔다. 호출 확대는 실제로 했을 때만 보인다. */
export function callSteps(i: Incident): CallStep[] {
  const help = i.source === 'manual_help';
  const accepted = i.recipients.find((r) => r.acceptedAt)?.acceptedAt ?? null;
  const { first, later } = callWaves(i);
  const called = first[0]?.requestedAt ?? null;
  const nearestOnly = first.length === 1 && first[0].role === 'zone_peer';
  const list: CallStep[] = [{ key: 'detect', label: help ? '도움 요청' : '충격 감지', at: i.detectedAt, basis: help ? 'person' : 'system' }];
  // 직접 도움을 요청한 사람에게는 본인 확인을 하지 않는다. 서버는 바로 동료를 부른다.
  if (!help)
    list.push({
      key: 'self',
      label: '본인 확인 15초',
      at: i.workerRespondedAt ?? (called ? i.workerDueAt : null),
      note: i.workerResponse === 'okay' ? '“괜찮아요”' : i.workerResponse === 'help_needed' ? '“도와주세요”' : called ? '응답 없음' : '',
    });
  list.push({
    key: 'call',
    label: !called
      ? '동료 호출'
      : nearestOnly
        ? '가장 가까운 동료 호출'
        : first.some((r) => r.role !== 'zone_peer')
          ? '반장·지정 동료 호출'
          : '주변 동료 호출',
    at: called,
    note: first.map((r) => r.name).join(', '),
  });
  if (later.length) {
    const peers = later.filter((r) => r.role === 'zone_peer').length;
    const contacts = later.length - peers;
    const who = [contacts && `반장·지정 동료 ${contacts}명`, peers && `주변 동료 ${peers}명`].filter(Boolean).join(', ');
    list.push({ key: 'expand', label: '호출 확대', at: later[0].requestedAt, note: `수락이 없어 ${who} 더 부름` });
  }
  list.push(
    { key: 'accept', label: '수락', at: accepted },
    { key: 'arrive', label: '현장 도착', at: i.arrivedAt },
    { key: 'observe', label: '상태 확인', at: i.observedAt, note: i.observation ? OBS_LABEL[i.observation] : '' },
    { key: 'close', label: '종료', at: i.closedAt, note: i.resolution ? RESOLUTION_LABEL[i.resolution] : '' },
  );
  return list;
}

/** 타임라인의 'incident.zone_requested' 문구. 서버 details로 처음 부른 것과 확대한 것을 나눈다. */
export function zoneRequestTitle(details: unknown) {
  const d = (details ?? {}) as { recipientIds?: unknown[]; selection?: string; area?: string };
  if (Array.isArray(d.recipientIds))
    return `호출 확대 · ${d.area === 'site' ? '현장 전체' : '같은 동과 100m 안'} 동료 ${d.recipientIds.length}명`;
  if (d.selection === 'distance') return '가장 가까운 동료 호출';
  return '주변 동료 호출';
}
