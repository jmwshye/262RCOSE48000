import { useEffect, useRef, useState } from 'react';
import type { SitePlan, SiteSnapshot } from '../types';
import { DEMO_SITE_ID, demoPlan, demoSnapshot } from './demo';
import { liveSnapshot, type LiveConfig } from './live';

export type Source = { kind: 'demo' } | ({ kind: 'live' } & LiveConfig);

const KEY = 'safeloop-admin';

function read<T>(k: string): T | null {
  try {
    const v = localStorage.getItem(`${KEY}.${k}`);
    return v ? (JSON.parse(v) as T) : null;
  } catch {
    return null;
  }
}
function write(k: string, v: unknown) {
  try {
    if (v === null) localStorage.removeItem(`${KEY}.${k}`);
    else localStorage.setItem(`${KEY}.${k}`, JSON.stringify(v));
  } catch {
    /* 저장이 막힌 브라우저: 화면은 그대로 동작 */
  }
}

/** 배포한 서버 주소. 빌드할 때 VITE_SAFELOOP_API_URL로 바꿀 수 있다. */
export const DEFAULT_API_URL: string = import.meta.env.VITE_SAFELOOP_API_URL || 'https://safeloop-api.onrender.com';

/**
 * 고른 데이터. 처음 열면 아무것도 고르지 않은 상태(null)라 로그인 화면이 먼저 나온다(12/15: 실제 배포 기준).
 * 시연 데이터는 사람이 직접 고를 때만 쓰고, 쓰는 동안 화면에 늘 표시한다.
 */
export const loadSource = (): Source | null => read<Source>('source');
export const saveSource = (s: Source | null) => write('source', s);

/** 현장 부지. 서버에 연결했으면 서버 값을 받아 여기에도 둔다(체험 현장은 이 브라우저에만). */
export function loadPlan(siteId: string): SitePlan {
  return read<SitePlan>(`plan.${siteId}`) ?? (siteId === DEMO_SITE_ID ? demoPlan() : { boundary: [], zones: [], updatedAt: null });
}
export function savePlan(siteId: string, plan: SitePlan | null) {
  write(`plan.${siteId}`, plan);
}

export type Load = { snapshot: SiteSnapshot | null; error: string | null; loadedAt: number | null; refresh: () => void };

/** 진행 중 호출을 놓치지 않게 주기적으로 다시 읽는다(서버 안내: 진행 중 호출은 주기적으로 조회). */
export function useSnapshot(source: Source): Load {
  const [snapshot, setSnapshot] = useState<SiteSnapshot | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loadedAt, setLoadedAt] = useState<number | null>(null);
  const [tick, setTick] = useState(0);
  const key = JSON.stringify(source);
  const latest = useRef(key);
  latest.current = key;

  useEffect(() => {
    setSnapshot(null);
    setError(null);
  }, [key]);

  useEffect(() => {
    let stopped = false;
    const run = async () => {
      try {
        const s = source.kind === 'demo' ? demoSnapshot() : await liveSnapshot(source);
        if (stopped || latest.current !== key) return;
        setSnapshot(s);
        setError(null);
        setLoadedAt(Date.now());
      } catch (e) {
        if (!stopped) setError(e instanceof Error ? e.message : String(e));
      }
    };
    run();
    const id = setInterval(run, source.kind === 'demo' ? 2_000 : 5_000);
    return () => {
      stopped = true;
      clearInterval(id);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key, tick]);

  return { snapshot, error, loadedAt, refresh: () => setTick((t) => t + 1) };
}

/** 1초마다 다시 그려 경과 시간을 갱신한다 */
export function useNow(ms = 1_000) {
  const [now, setNow] = useState(Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), ms);
    return () => clearInterval(id);
  }, [ms]);
  return now;
}
