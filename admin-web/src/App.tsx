import { useEffect, useState, type ReactNode } from 'react';
import { loadPlan, loadSource, savePlan, saveSource, useNow, useSnapshot, type Source } from './data/store';
import { SignIn } from './pages/SignIn';
import { putServerPlan, serverPlan } from './data/live';
import type { SitePlan } from './types';
import { STATUS_LABEL, elapsed } from './format';
import { Dashboard } from './pages/Dashboard';
import { ZoneBoardPage } from './pages/ZoneBoard';
import { LiveLocationPage } from './pages/LiveLocation';
import { SitePlanEditor } from './pages/SitePlanEditor';
import { CallDetail } from './pages/CallDetail';
import { CallsPage, RisksPage, TimelinePage, WorkersPage } from './pages/Lists';
import { Connect } from './pages/Connect';
import { WorkRecords } from './pages/WorkRecords';
import { Reports } from './pages/Reports';
import { makeActions } from './data/actions';

export type Route =
  | { page: 'dashboard' | 'live' | 'zones' | 'plan' | 'calls' | 'risks' | 'workers' | 'timeline' | 'work' | 'reports' | 'connect' }
  | { page: 'call'; id: string };

const parse = (h: string): Route => {
  const [page, id] = h.replace(/^#\/?/, '').split('/');
  if (page === 'call' && id) return { page: 'call', id };
  const pages = ['dashboard', 'live', 'zones', 'plan', 'calls', 'risks', 'workers', 'timeline', 'work', 'reports', 'connect'] as const;
  return { page: (pages as readonly string[]).includes(page) ? (page as (typeof pages)[number]) : 'dashboard' };
};
const hashOf = (r: Route) => (r.page === 'call' ? `#/call/${r.id}` : `#/${r.page}`);

const I = {
  pin: 'M12 21s-6.5-6.2-6.5-11A6.5 6.5 0 0 1 18.5 10c0 4.8-6.5 11-6.5 11zM12 12.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5z',
  dash: 'M4 4h7v7H4zM13 4h7v4h-7zM13 10h7v10h-7zM4 13h7v7H4z',
  zones: 'M3 5l6-2 6 2 6-2v16l-6 2-6-2-6 2zM9 3v16M15 5v16',
  plan: 'M4 7l8-4 8 4-8 4zM4 12l8 4 8-4M4 17l8 4 8-4',
  call: 'M12 3v4M5.6 5.6l2.8 2.8M3 12h4M18.4 5.6l-2.8 2.8M21 12h-4M7 21h10l-1-7H8z',
  risk: 'M12 3l10 18H2zM12 10v5M12 18v.5',
  people: 'M9 11a4 4 0 100-8 4 4 0 000 8zM2 21v-1a6 6 0 0112 0v1M16 3.5a4 4 0 010 7.5M22 21v-1a6 6 0 00-4-5.6',
  time: 'M12 21a9 9 0 100-18 9 9 0 000 18zM12 7v5l3 2',
  clock: 'M8 2v4M16 2v4M3 9h18M5 4h14a2 2 0 012 2v14a2 2 0 01-2 2H5a2 2 0 01-2-2V6a2 2 0 012-2zM8 14h3M8 17h6',
  doc: 'M14 3H6a2 2 0 00-2 2v14a2 2 0 002 2h12a2 2 0 002-2V9zM14 3v6h6M8 13h8M8 17h5',
  plug: 'M9 2v6M15 2v6M6 8h12v4a6 6 0 01-12 0zM12 18v4',
};
const Icon = ({ d }: { d: string }) => (
  <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
    <path d={d} />
  </svg>
);

/** 처음에는 로그인 화면. 서버에 로그인했거나 시연 데이터를 직접 고른 뒤에만 관리 화면을 연다(12/15). */
export default function App() {
  const [source, setSourceState] = useState<Source | null>(loadSource);
  const choose = (next: Source | null) => {
    saveSource(next);
    setSourceState(next);
    location.hash = '#/dashboard';
    scrollTo({ top: 0 });
  };
  if (!source) return <SignIn onConnect={choose} />;
  return <Workspace source={source} setSource={choose} signOut={() => choose(null)} />;
}

function Workspace({ source, setSource, signOut }: { source: Source; setSource: (s: Source) => void; signOut: () => void }) {
  const [route, setRoute] = useState<Route>(() => parse(location.hash));
  const { snapshot: s, error, loadedAt, refresh } = useSnapshot(source);
  const act = makeActions(source, refresh);
  const now = useNow();
  const siteId = s?.site.id ?? (source.kind === 'live' ? source.siteId : 'demo-site');
  const [plan, setPlan] = useState<SitePlan>(() => loadPlan(siteId));
  useEffect(() => setPlan(loadPlan(siteId)), [siteId]);
  const [planError, setPlanError] = useState<string | null>(null);
  // 서버에 연결했으면 서버 도면을 받는다. 서버에 없으면 이 브라우저에 그려 둔 것을 그대로 쓴다.
  useEffect(() => {
    if (source.kind !== 'live') return;
    let stop = false;
    serverPlan(source)
      .then((p) => {
        if (stop || !p) return;
        savePlan(source.siteId, p);
        setPlan(loadPlan(source.siteId));
      })
      .catch(() => {});
    return () => {
      stop = true;
    };
  }, [source]);

  useEffect(() => {
    const on = () => setRoute(parse(location.hash));
    addEventListener('hashchange', on);
    return () => removeEventListener('hashchange', on);
  }, []);
  const go = (r: Route) => {
    location.hash = hashOf(r);
    scrollTo({ top: 0 });
  };

  const active = s?.incidents.filter((i) => i.status !== 'closed') ?? [];
  const noPush = !!s?.incidents.some((i) => i.recipients.some((r) => r.delivery === 'unavailable'));
  const checks = source.kind === 'live' && s ? s.missing.length + (noPush ? 1 : 0) : 0;
  const openRisks = s?.risks.filter((r) => r.status === 'open').length ?? 0;

  const nav: { r: Route; label: string; icon: string; badge?: ReactNode; code: string }[] = [
    { r: { page: 'dashboard' }, label: '현장 대시보드', icon: I.dash, code: 'W-1' },
    { r: { page: 'live' }, label: '실시간 위치', icon: I.pin, code: 'W-10' },
    { r: { page: 'zones' }, label: '동·층 현황판', icon: I.zones, code: 'W-9' },
    { r: { page: 'calls' }, label: '호출 기록', icon: I.call, code: 'W-7', badge: active.length ? <span className="nav-badge danger">{active.length}</span> : null },
    { r: { page: 'risks' }, label: '위험 신고 · 조치', icon: I.risk, code: 'W-3', badge: openRisks ? <span className="nav-badge">{openRisks}</span> : null },
    { r: { page: 'workers' }, label: '작업자 관리', icon: I.people, code: 'W-2' },
    { r: { page: 'timeline' }, label: '안전 타임라인', icon: I.time, code: 'W-4' },
    { r: { page: 'work' }, label: '근로 기록', icon: I.clock, code: 'W-5' },
    { r: { page: 'reports' }, label: '보고서', icon: I.doc, code: 'W-6' },
    { r: { page: 'plan' }, label: '현장 경계', icon: I.plan, code: 'W-8' },
  ];
  const current = route.page === 'call' ? 'calls' : route.page;
  // 폰에서는 메뉴가 옆으로 밀리는 한 줄이라 지금 화면 메뉴가 보이게 당긴다
  useEffect(() => {
    document.querySelector('.side nav a.on')?.scrollIntoView({ block: 'nearest', inline: 'center' });
  }, [current]);

  let body: ReactNode;
  if (route.page === 'connect') body = <Connect source={source} onChange={setSource} onSignOut={signOut} />;
  else if (!s) body = <div className="loading">{error ? <p className="note note-danger">{error}</p> : '불러오는 중…'}</div>;
  else
    switch (route.page) {
      case 'live':
        body = <LiveLocationPage source={source} plan={plan} go={go} />;
        break;
      case 'zones':
        body = <ZoneBoardPage s={s} plan={plan} loadedAt={loadedAt} now={now} go={go} />;
        break;
      case 'plan':
        body = (
          <SitePlanEditor
            site={s.site}
            saved={plan}
            isDemo={source.kind === 'demo'}
            onSave={(p) => {
              savePlan(s.site.id, p);
              setPlan(loadPlan(s.site.id));
              setPlanError(null);
              // 서버에도 저장해야 작업자 앱의 '가는 중' 화면에 부지와 동이 보인다.
              if (source.kind === 'live' && p)
                putServerPlan(source, p).catch((e: Error) => setPlanError(`이 브라우저에는 저장했지만 서버에는 저장하지 못했어요. ${e.message}`));
            }}
          />
        );
        if (planError) body = (<>{body}<p className="note note-danger" role="alert">{planError}</p></>);
        break;
      case 'calls':
        body = <CallsPage s={s} now={now} go={go} />;
        break;
      case 'call':
        body = <CallDetail i={s.incidents.find((i) => i.id === route.id)} now={now} onBack={() => go({ page: 'calls' })} act={act} />;
        break;
      case 'risks':
        body = <RisksPage s={s} now={now} act={act} />;
        break;
      case 'workers':
        body = <WorkersPage s={s} act={act} />;
        break;
      case 'timeline':
        body = <TimelinePage s={s} />;
        break;
      case 'work':
        body = <WorkRecords source={source} />;
        break;
      case 'reports':
        body = <Reports source={source} />;
        break;
      default:
        body = <Dashboard s={s} plan={plan} now={now} go={go} />;
    }

  return (
    <div className="shell">
      <aside className="side">
        <a className="brand" href="#/dashboard">
          <span className="logo" aria-hidden>
            <svg viewBox="0 0 32 32" width="30" height="30">
              <circle cx="12" cy="16" r="7.5" fill="none" stroke="#FFC20E" strokeWidth="3.2" />
              <circle cx="20" cy="16" r="7.5" fill="none" stroke="#fff" strokeWidth="3.2" />
            </svg>
          </span>
          <span>
            <b>안전고리</b>
            <small>현장 관리</small>
          </span>
        </a>
        {s && (
          <div className="site-chip">
            <b>{s.site.name}</b>
            <small>코드 {s.site.code}</small>
          </div>
        )}
        <nav>
          {nav.map((n) => (
            <a key={n.code} href={hashOf(n.r)} className={current === n.r.page ? 'on' : ''}>
              <Icon d={n.icon} />
              <span>{n.label}</span>
              {n.badge}
            </a>
          ))}
        </nav>
        <div className="side-foot">
          <a href="#/connect" className={`source ${source.kind}`}>
            <Icon d={I.plug} />
            <span>{source.kind === 'demo' ? '시연 데이터' : '서버 연결됨'}</span>
            {checks > 0 && <span className="source-checks">확인할 것 {checks}</span>}
          </a>
          <p>사람이 확인하기 전의 센서 결과는 사고로 확정하지 않아요.</p>
        </div>
      </aside>

      <div className="main">
        {source.kind === 'demo' && <div className="demo-strip">시연 데이터 · 지어낸 현장과 이름입니다 · 알림을 보내지 않아요</div>}
        {active.length > 0 && route.page !== 'dashboard' && (
          <button className="call-strip" onClick={() => go(active.length === 1 ? { page: 'call', id: active[0].id } : { page: 'calls' })}>
            <span className="pulse" />
            <b>{STATUS_LABEL[active[0].status]}</b> {active[0].worker.name} · {active[0].zone} · {elapsed(active[0].detectedAt, now)} 경과
            {active.length > 1 && ` 외 ${active.length - 1}건`}
            <span className="call-strip-go">보기 →</span>
          </button>
        )}
        <header className="top">
          <div className="crumb">{nav.find((n) => n.r.page === current)?.label ?? (route.page === 'connect' ? '데이터 연결' : '')}</div>
          <div className="top-right">
            {error && s && <span className="stale">최근 갱신 실패 · {error}</span>}
            <span className="clock">{new Date(now).toLocaleTimeString('ko-KR', { timeZone: 'Asia/Seoul', hour12: false })}</span>
            <a className="btn-119" href="tel:119" title="전화 화면만 엽니다. 신고 접수로 기록하지 않아요.">
              119 전화
            </a>
          </div>
        </header>
        <main className="content">
          {/* 서버 준비 상태는 데이터 연결 화면에 모은다. 다른 화면에서는 왼쪽 아래 연결 표시에 개수만 보인다. */}
          {source.kind === 'live' && s && s.missing.length > 0 && route.page === 'connect' && (
            <details className="missing">
              <summary>서버에 아직 없는 것 {s.missing.length}가지 · 화면 숫자에 영향</summary>
              <ul>
                {s.missing.map((m) => (
                  <li key={m}>{m}</li>
                ))}
              </ul>
            </details>
          )}
          {/* 푸시를 못 보낸 것은 호출을 볼 때 알아야 한다. 호출 화면과 연결 화면에서 보인다. */}
          {noPush && (route.page === 'calls' || route.page === 'call' || route.page === 'connect') && (
            <p className="note note-warn">서버에 푸시(FCM) 설정이 없어 호출 알림이 실제 폰으로 가지 않았어요. 기록만 남습니다.</p>
          )}
          {body}
        </main>
      </div>
    </div>
  );
}
