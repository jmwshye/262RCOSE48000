import { useMemo, useRef, useState } from 'react';
import { SiteMap, type MapMarker } from '../components/SiteMap';
import { Badge, Basis, Empty, PageHead } from '../components/ui';
import { useLiveLocations } from '../data/liveLocations';
import { useNow, type Source } from '../data/store';
import { hhmmss } from '../format';
import { contains } from '../geo';
import { ageSeconds, agoLabel, classify, drawn, errorRingM, NEEDS_CHECK, sortWorkers, STATE_TEXT, type LiveState, type LiveWorker } from '../liveLocation';
import type { SitePlan } from '../types';
import type { Route } from '../App';

type Row = { w: LiveWorker; state: LiveState; age: number | null; inZone: string | null };

const TONE: Partial<Record<LiveState, 'danger' | 'warn'>> = { calling: 'danger', lost: 'warn', not_carried: 'warn', outside: 'warn' };
const LABEL_LIMIT = 8;

/** W-10 실시간 위치: 출근 중인 사람의 지금 위치(시스템 추정)를 도면 한 장에. 지나온 길은 없다. */
export function LiveLocationPage({ source, plan, go }: { source: Source; plan: SitePlan; go: (r: Route) => void }) {
  const live = useLiveLocations(source);
  const now = useNow(1_000);
  const [selected, setSelected] = useState<string | null>(null);
  const [fitKey, setFitKey] = useState(0);
  const list = useRef<HTMLDivElement>(null);
  const isDemo = source.kind === 'demo';
  const serverNow = now + live.offsetMs;
  const sinceOk = live.lastOkAt ? (now - live.lastOkAt) / 1000 : null;
  const disconnected = live.data !== null && ((sinceOk ?? 0) >= 60 || live.failures >= 2);

  const rows: Row[] = useMemo(() => {
    if (!live.data) return [];
    return sortWorkers(
      live.data.workers.map((w) => ({
        w,
        state: classify(w, serverNow, plan.boundary),
        age: ageSeconds(w, serverNow),
        inZone: w.location ? plan.zones.find((z) => contains(z.polygon, w.location!))?.name ?? null : null,
      })),
    );
  }, [live.data, serverNow, plan]);

  const markers: MapMarker[] = useMemo(() => {
    const shown = rows.filter((r) => drawn(r.state, r.w));
    const unclusteredMany = shown.length > LABEL_LIMIT;
    return shown.map((r) => ({
      id: r.w.userId,
      at: r.w.location!,
      state: r.state,
      name: r.w.name,
      ringM: errorRingM(r.state, r.w),
      label: !unclusteredMany || r.state === 'calling' || r.state === 'responding' || r.state === 'outside',
      selected: r.w.userId === selected,
      faded: disconnected,
    }));
    // serverNow는 1초마다 바뀌지만 점 모양은 rows가 바뀔 때만 다시 그리면 된다
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [rows.map((r) => `${r.w.userId}:${r.state}:${r.w.location?.latitude}:${r.w.location?.longitude}`).join('|'), selected, disconnected]);

  const pick = (id: string, fromMap: boolean) => {
    setSelected(id);
    if (fromMap) list.current?.querySelector(`[data-id="${CSS.escape(id)}"]`)?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
  };

  if (live.forbidden) return <><PageHead title="실시간 위치" /><Empty>이 현장의 반장만 볼 수 있어요.</Empty></>;
  if (!live.data) {
    return (
      <>
        <PageHead title="실시간 위치" />
        {live.error ? (
          <div className="empty">
            <p>위치를 불러오지 못했어요. 10초 뒤 다시 시도해요.</p>
            <button className="btn" onClick={live.retry}>지금 다시 시도</button>
          </div>
        ) : (
          <div className="loading">불러오는 중…</div>
        )}
      </>
    );
  }

  const onMap = rows.filter((r) => drawn(r.state, r.w)).length;
  const needs = rows.filter((r) => NEEDS_CHECK.includes(r.state)).length;
  const callRow = rows.find((r) => r.state === 'calling');
  const checkRows = rows.filter((r) => r.state !== 'calling' && r.state !== 'responding' && r.state !== 'stale' && r.state !== 'fresh');
  const okRows = rows.filter((r) => r.state === 'stale' || r.state === 'fresh');
  const topRows = rows.filter((r) => r.state === 'calling' || r.state === 'responding');
  const hasPlan = plan.boundary.length >= 3;

  const updated =
    sinceOk === null ? null : sinceOk < 20 ? (
      <span className="live-updated">{agoLabel(sinceOk) === '방금' ? '방금 갱신' : `${agoLabel(sinceOk)} 갱신`}</span>
    ) : (
      <span className="live-updated late">갱신이 늦어요 · {agoLabel(sinceOk)}</span>
    );

  const row = (r: Row) => {
    const acc = r.state !== 'uncertain' && r.w.location && r.w.location.accuracyM > 30 ? ` ±${Math.round(r.w.location.accuracyM)} m` : '';
    const when = r.age === null ? '' : r.state === 'calling' || r.state === 'responding' || r.state === 'stale' || r.state === 'fresh' || r.state === 'lost' ? ` · ${agoLabel(r.age)}` : '';
    const text = r.state === 'uncertain' ? `${STATE_TEXT.uncertain} (±${Math.round(r.w.location!.accuracyM)} m)` : STATE_TEXT[r.state];
    return (
      <button key={r.w.userId} data-id={r.w.userId} className={`live-row${r.w.userId === selected ? ' on' : ''}`}
        onClick={() => drawn(r.state, r.w) && pick(r.w.userId, false)}>
        <div className="live-row-top">
          <i className={`dot dot-${r.state}`} aria-hidden />
          <b>{r.w.name}</b>
          <span>{r.w.occupation ?? ''}</span>
        </div>
        <div className="live-row-sub">
          {TONE[r.state] ? <Badge tone={TONE[r.state]}>{text}</Badge> : <span className="live-state">{text}</span>}
          <span>{acc}{when}</span>
          {r.state === 'calling' && <Basis kind="system" />}
        </div>
        <div className="live-row-sub muted">
          {r.inZone && <span>지금 {r.inZone} 윤곽 안 <Basis kind="system" /></span>}
          <span>출근 때 고른 구역: {r.w.zone ?? '구역 미선택'} {r.w.zone && <Basis kind="person" />}</span>
        </div>
      </button>
    );
  };

  return (
    <div className="live-page">
      <PageHead
        title="실시간 위치"
        desc={`출근 중 ${rows.length}명 · 도면에 ${onMap}명 · 확인 필요 ${needs}명`}
        right={<>{isDemo && <Badge tone="warn">시연 화면 · 가짜 데이터</Badge>}{updated}</>}
      />

      {callRow && (
        <button className="live-call" onClick={() => go({ page: 'call', id: callRow.w.call!.incidentId })}>
          <b>호출 중</b> · {callRow.w.name} · {callRow.inZone ?? callRow.w.zone ?? '구역 미확인'}
          {callRow.age !== null && ` · 위치 ${agoLabel(callRow.age)}`}
          <span className="alert-go">상세 보기 →</span>
        </button>
      )}

      {disconnected && (
        <p className="note note-warn live-lost" role="alert">
          서버와 연결이 끊겼어요. 보이는 위치는 {live.lastOkAt ? hhmmss(new Date(live.lastOkAt).toISOString()) : '-'} 기준이에요. 다시 연결하는 중…
        </p>
      )}

      <div className="live-grid">
        <div className="live-map">
          {hasPlan ? (
            <>
              <SiteMap plan={plan} center={null} tiles={false} height="100%" markers={markers}
                onMarkerClick={(id) => pick(id, true)} focusId={selected} fitKey={fitKey} />
              <button className="btn btn-sm live-fit" onClick={() => setFitKey((k) => k + 1)}>부지에 맞춤</button>
              <ul className="live-legend" aria-label="범례">
                <li><i className="dot dot-fresh" />최신(2분 안)</li>
                <li><i className="dot dot-stale" />오래됨(2~5분)</li>
                <li><i className="dot dot-calling" />호출 중</li>
                <li><i className="dot dot-responding" />가는 중</li>
                <li><i className="dot dot-outside" />경계 밖</li>
                <li><i className="ring" />점선 원 = 오차 범위</li>
              </ul>
              {rows.length > 0 && onMap === 0 && <p className="live-none">도면에 표시할 위치가 없어요. 목록에서 사람마다 이유를 볼 수 있어요.</p>}
            </>
          ) : (
            <div className="empty">
              <p>현장 경계를 아직 그리지 않았어요. 경계와 동을 그리면 여기에 작업자 위치가 보여요.</p>
              <button className="btn" onClick={() => go({ page: 'plan' })}>현장 경계 그리기</button>
            </div>
          )}
        </div>

        <div className="live-list" ref={list}>
          {rows.length === 0 && <Empty>지금 출근 중인 사람이 없어요.</Empty>}
          {topRows.map(row)}
          {checkRows.length > 0 && <h3 className="live-head">확인 필요 · {checkRows.length}명</h3>}
          {checkRows.map(row)}
          {okRows.length > 0 && <h3 className="live-head">위치 확인됨 · {okRows.length}명</h3>}
          {okRows.map(row)}
        </div>
      </div>

      <p className="live-basis">
        <Basis kind="system" /> 위치는 폰 GPS 값이에요. 실내에서는 수십 m 틀릴 수 있어요. 층은 알 수 없어요. 지나온 길은 저장하지 않고, 퇴근하면 지워요.
      </p>
    </div>
  );
}
