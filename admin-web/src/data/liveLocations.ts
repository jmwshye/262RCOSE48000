// W-10 실시간 위치. 서버 GET /sites/{siteId}/live-locations 를 10초마다 읽는다. 위치는 이 브라우저에 저장하지 않는다.
import { useEffect, useRef, useState } from 'react';
import { centroid } from '../geo';
import type { LiveSnapshot, LiveWorker } from '../liveLocation';
import type { LatLng } from '../types';
import { demoPlan, demoSnapshot } from './demo';
import { ApiError, call, type LiveConfig } from './live';
import type { Source } from './store';

export const POLL_MS = 10_000;

export const fetchLiveLocations = (cfg: LiveConfig) =>
  call<LiveSnapshot>(cfg.baseUrl, `/sites/${cfg.siteId}/live-locations`, { token: cfg.token });

/** 점에서 동쪽 e m, 북쪽 n m */
const move = (p: LatLng, e: number, n: number): LatLng => ({
  latitude: p.latitude + (n / 6_371_000) * (180 / Math.PI),
  longitude: p.longitude + (e / (6_371_000 * Math.cos((p.latitude * Math.PI) / 180))) * (180 / Math.PI),
});

/**
 * 시연 데이터(가짜). 시연 현장의 출근자에게 상태표의 모든 상태를 한 번 이상 준다.
 * 호출 대상과 가는 중인 사람은 시연 호출(W-1)과 같고, 가는 중인 사람은 시간이 지나며 다가간다.
 */
export function demoLiveLocations(now = Date.now()): LiveSnapshot {
  const s = demoSnapshot(now);
  const zone = (name: string) => centroid(demoPlan().zones.find((z) => z.name === name)!.polygon);
  const iso = (ms: number) => new Date(ms).toISOString();
  const calls = new Map<string, LiveWorker['call']>();
  for (const i of s.incidents.filter((x) => x.status !== 'closed')) {
    if (i.responderId) calls.set(i.responderId, { incidentId: i.id, role: 'responder' });
    calls.set(i.worker.userId, { incidentId: i.id, role: 'subject' });
  }
  const live = s.incidents.find((i) => i.status !== 'closed');
  const walked = live ? Math.min(1, Math.max(0, (now - Date.parse(live.detectedAt) - 28_000) / 70_000)) : 0;
  const from = move(zone('103동'), -6, 10), to = move(zone('102동'), 4, -6);
  // [위치, 오차 m, 위치 나이 초, 휴대 상태]. null 위치 = 위치 없음, 나이 400초 넘음 = 끊김
  const plan: Record<string, [LatLng | null, number, number, 'carried' | 'not_carried']> = {
    u0: [move(zone('101동'), -8, 4), 8, 12, 'carried'],
    u1: [move(zone('102동'), -12, 8), 12, 35, 'carried'],
    u2: [move(zone('102동'), 4, -6), 15, 40, 'carried'],
    u3: [{ latitude: from.latitude + (to.latitude - from.latitude) * walked, longitude: from.longitude + (to.longitude - from.longitude) * walked }, 18, 8, 'carried'],
    u5: [move(zone('101동'), -2, 6), 45, 22, 'carried'],
    u6: [move(zone('103동'), 2, -20), 10, 190, 'carried'],
    u7: [null, 0, 420, 'carried'],
    u8: [move(zone('102동'), 14, 10), 9, 55, 'carried'],
    u9: [null, 0, 30, 'carried'],
    u10: [null, 0, 25, 'not_carried'],
    u11: [move(zone('지하주차장 램프'), 0, 0), 140, 15, 'carried'],
    u12: [move(zone('가설사무소'), 70, -30), 8, 18, 'carried'],
  };
  const workers = s.workers
    .filter((w) => w.checkedInAt && !w.checkedOutAt && w.userId !== s.site.foremanId && plan[w.userId])
    .map((w): LiveWorker => {
      const [at, acc, age, state] = plan[w.userId];
      return {
        userId: w.userId,
        name: w.name,
        occupation: w.occupation,
        attendanceId: w.attendanceId!,
        checkedInAt: w.checkedInAt!,
        zone: w.zone ?? null,
        device: { state, observedAt: iso(now - age * 1000), receivedAt: iso(now - age * 1000 + 600) },
        location: at && age < 300 ? { ...at, accuracyM: acc, capturedAt: iso(now - age * 1000 - 400) } : null,
        call: calls.get(w.userId) ?? null,
      };
    });
  return { now: iso(now), workers };
}

export type LiveLocations = {
  data: LiveSnapshot | null;
  /** 서버 now − 이 PC 시각. 1초마다 나이를 다시 계산할 때 쓴다(PC 시계가 틀려도 맞다) */
  offsetMs: number;
  lastOkAt: number | null;
  failures: number;
  error: string | null;
  forbidden: boolean;
  retry: () => void;
};

/** 10초마다 읽는다. 탭이 숨겨지면 멈추고, 다시 보이면 바로 한 번 읽는다. */
export function useLiveLocations(source: Source): LiveLocations {
  const [data, setData] = useState<LiveSnapshot | null>(null);
  const [offsetMs, setOffset] = useState(0);
  const [lastOkAt, setLastOk] = useState<number | null>(null);
  const [failures, setFailures] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [forbidden, setForbidden] = useState(false);
  const [tick, setTick] = useState(0);
  const key = JSON.stringify(source);
  const latest = useRef(key);
  latest.current = key;

  useEffect(() => {
    let stopped = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const run = async () => {
      clearTimeout(timer);
      if (document.visibilityState === 'hidden') return;
      try {
        const snap = source.kind === 'demo' ? demoLiveLocations() : await fetchLiveLocations(source);
        if (stopped || latest.current !== key) return;
        setData(snap);
        setOffset(Date.parse(snap.now) - Date.now());
        setLastOk(Date.now());
        setFailures(0);
        setError(null);
        setForbidden(false);
      } catch (e) {
        if (stopped) return;
        setFailures((n) => n + 1);
        setForbidden(e instanceof ApiError && e.status === 403);
        setError(e instanceof Error ? e.message : String(e));
      }
      if (!stopped) timer = setTimeout(run, POLL_MS);
    };
    const onVisible = () => {
      if (document.visibilityState === 'visible') run();
    };
    run();
    document.addEventListener('visibilitychange', onVisible);
    return () => {
      stopped = true;
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', onVisible);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key, tick]);

  return { data, offsetMs, lastOkAt, failures, error, forbidden, retry: () => setTick((t) => t + 1) };
}
