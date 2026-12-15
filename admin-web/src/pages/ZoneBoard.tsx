import { useState, type CSSProperties } from 'react';
import { DEMO_SITE_ID, KIND_LABEL } from '../data/demo';
import { elapsed, hhmm, hhmmss, STATUS_LABEL } from '../format';
import type { Floor, Incident, Risk, SitePlan, SiteSnapshot } from '../types';
import { floorBoard, floorLabel, heightLabel, incidentHeight, PERIOD_LABEL, rangeLabel, type Bracket, type Cell, type Column, type Entry, type FloorFix, type Period } from '../floorBoard';
import { UNASSIGNED, zoneBoard } from '../zoneBoard';
import { SiteMap, type ZoneLabel } from '../components/SiteMap';
import { Badge, Basis, Card, Empty, Note, PageHead } from '../components/ui';
import type { Route } from '../App';

/** 한 층 칸의 높이(px). 범위 괄호의 위치를 이 값으로 계산한다. */
const ROW = 60;

type Pick = { col: string; floor: Floor | 'unknown' } | { col: string; bracket: string };

const bracketKey = (b: Bracket) => `${b.from}:${b.to}`;
const day = (iso: string) => new Date(iso).toLocaleDateString('ko-KR', { timeZone: 'Asia/Seoul', month: 'numeric', day: 'numeric' });
const has = (c: Cell) => c.open.length + c.recheck.length + c.impacts.length + c.calls.length > 0;

function fixText(fix: FloorFix, kind: 'risk' | 'incident') {
  if (!fix) return { basis: null, text: '층 모름' };
  const where = rangeLabel(fix.from, fix.to);
  if (fix.basis === 'system') return { basis: 'system' as const, text: `${where} · 기압으로 추정한 범위` };
  if (fix.basis === 'work_zone') return { basis: null, text: `${where} · 출근 때 고른 구역(사고 순간 층이 아닐 수 있음)` };
  return { basis: 'person' as const, text: `${where} · ${kind === 'risk' ? '신고자가 고른 층' : '도착한 동료가 고른 층'}` };
}

function FloorSource({ fix, kind }: { fix: FloorFix; kind: 'risk' | 'incident' }) {
  const f = fixText(fix, kind);
  return (
    <span className="fb-src">
      {f.basis && <Basis kind={f.basis} />} {f.text}
    </span>
  );
}

function CellView({ c, on, onClick }: { c: Cell; on: boolean; onClick: () => void }) {
  if (!has(c))
    return (
      <button className={`fb-cell empty${on ? ' on' : ''}`} onClick={onClick} aria-label={`${c.floor === 0 ? '층 모름' : floorLabel(c.floor)} 기록 없음`}>
        ·
      </button>
    );
  return (
    <button className={`fb-cell lv${c.level}${c.calls.length ? ' call' : ''}${on ? ' on' : ''}`} onClick={onClick}>
      {c.calls.length > 0 && <span className="fb-call">호출 중</span>}
      {c.open.length > 0 && <b>미조치 {c.open.length}</b>}
      {c.recheck.length > 0 && <span>재확인 {c.recheck.length}</span>}
      {c.impacts.length > 0 && (
        <span>
          감지 {c.impacts.length} · {c.people}명{c.repeated && <i className="fb-rep">반복</i>}
        </span>
      )}
    </button>
  );
}

function ColumnView({ col, axis, attended, pick, setPick }: { col: Column; axis: Floor[]; attended: number; pick: Pick | null; setPick: (p: Pick) => void }) {
  const isOn = (f: Floor | 'unknown') => !!pick && pick.col === col.name && 'floor' in pick && pick.floor === f;
  return (
    <div className={`fb-col${col.name === UNASSIGNED ? ' fb-unassigned' : ''}`}>
      <div className="fb-head">
        <b>{col.name}</b>
        <span>지금 출근 {attended}명</span>
        {!col.configured && col.name !== UNASSIGNED && <span className="fb-warn">층 수 미정</span>}
      </div>
      <div className="fb-stack" style={{ height: axis.length * ROW } as CSSProperties}>
        {axis.map((f) => {
          const c = col.cells.get(f);
          return c ? <CellView key={f} c={c} on={isOn(f)} onClick={() => setPick({ col: col.name, floor: f })} /> : <div key={f} className="fb-none" aria-hidden />;
        })}
        {col.brackets.map((b) => {
          const top = axis.indexOf(b.to) * ROW;
          const height = (axis.indexOf(b.from) - axis.indexOf(b.to) + 1) * ROW;
          const on = !!pick && pick.col === col.name && 'bracket' in pick && pick.bracket === bracketKey(b);
          return (
            <button
              key={bracketKey(b)}
              className={`fb-bracket${b.calls.length ? ' call' : ''}${on ? ' on' : ''}`}
              style={{ top: top + 4, height: height - 8 }}
              onClick={() => setPick({ col: col.name, bracket: bracketKey(b) })}
              title={`${rangeLabel(b.from, b.to)} 중 어딘가 · 시스템 추정`}
            >
              <span>추정 {b.impacts.length + b.calls.filter((i) => !b.impacts.includes(i)).length}</span>
            </button>
          );
        })}
      </div>
      <CellView c={col.unknown} on={isOn('unknown')} onClick={() => setPick({ col: col.name, floor: 'unknown' })} />
    </div>
  );
}

function RiskItem({ e, now, go }: { e: Entry<Risk>; now: number; go: (r: Route) => void }) {
  const r = e.item;
  return (
    <li>
      <div>
        <b>{r.title}</b>
        <div className="muted">
          {elapsed(r.createdAt, now)} 전 신고{r.anonymous ? ' · 익명' : ''} · <FloorSource fix={e.fix} kind="risk" />
        </div>
      </div>
      <button className="link" onClick={() => go({ page: 'risks' })}>
        조치 →
      </button>
    </li>
  );
}

/** 기압 추정은 높이가 먼저다. 층은 관리자가 층 높이를 입력한 동에서만 괄호로 붙는다(12/6). */
function IncidentWhere({ i, fix }: { i: Incident; fix: FloorFix }) {
  const h = incidentHeight(i);
  if (h && fix?.basis === 'system')
    return (
      <span className="fb-src">
        <Basis kind="system" /> {heightLabel(h)} (약 {rangeLabel(fix.from, fix.to)}) · 기압으로 추정한 범위
      </span>
    );
  return (
    <>
      <FloorSource fix={fix} kind="incident" />
      {h && (
        <span className="fb-src">
          {' '}
          · <Basis kind="system" /> {heightLabel(h)} · 기압으로 추정한 높이
        </span>
      )}
    </>
  );
}

function IncidentItem({ i, fix, go }: { i: Incident; fix: FloorFix; go: (r: Route) => void }) {
  return (
    <li>
      <div>
        <b>
          {day(i.detectedAt)} {hhmm(i.detectedAt)} · {i.assessment ? KIND_LABEL[i.assessment.kind] : '판정 없음'} <Basis kind="system" />
        </b>
        <div className="muted">
          {i.status === 'closed' ? (i.workerResponse === 'okay' ? '본인이 괜찮다고 답함' : '종료') : STATUS_LABEL[i.status]} · <IncidentWhere i={i} fix={fix} />
        </div>
      </div>
      <button className="link" onClick={() => go({ page: 'call', id: i.id })}>
        기록 →
      </button>
    </li>
  );
}

function Detail({ col, pick, period, now, go }: { col: Column; pick: Pick; period: Period; now: number; go: (r: Route) => void }) {
  if ('bracket' in pick) {
    const b = col.brackets.find((x) => bracketKey(x) === pick.bracket);
    if (!b) return <Empty>선택한 범위가 없어요.</Empty>;
    const list = [...new Set([...b.calls, ...b.impacts])];
    return (
      <>
        <h3 className="fb-dt">
          {col.name} {rangeLabel(b.from, b.to)} 중 어딘가 <Basis kind="system" />
        </h3>
        <Note>기압으로 추정한 높이를 이 동에 입력한 층 높이로 바꾼 층 범위예요. 한 칸에 몰아 세지 않아요. 도착한 동료가 층을 고르면 그 층으로 옮겨집니다.</Note>
        <ul className="risk-list">
          {list.map((i) => (
            <IncidentItem key={i.id} i={i} fix={{ from: b.from, to: b.to, basis: 'system' }} go={go} />
          ))}
        </ul>
      </>
    );
  }
  const c = pick.floor === 'unknown' ? col.unknown : col.cells.get(pick.floor);
  if (!c) return <Empty>선택한 층이 없어요.</Empty>;
  const kinds = new Map<string, number>();
  c.impacts.forEach((e) => {
    const k = e.item.assessment ? KIND_LABEL[e.item.assessment.kind] : '판정 없음';
    kinds.set(k, (kinds.get(k) ?? 0) + 1);
  });
  return (
    <>
      <h3 className="fb-dt">
        {col.name} {pick.floor === 'unknown' ? '층 모름' : floorLabel(pick.floor)}
      </h3>
      {!has(c) && <Empty>이 층에는 지금 열린 신고도, {PERIOD_LABEL[period]} 감지도 없어요.</Empty>}
      {c.calls.length > 0 && (
        <section className="fb-sec">
          <h4>진행 중 호출 {c.calls.length}</h4>
          <ul className="risk-list">
            {c.calls.map((e) => (
              <IncidentItem key={e.item.id} i={e.item} fix={e.fix} go={go} />
            ))}
          </ul>
        </section>
      )}
      {c.open.length > 0 && (
        <section className="fb-sec">
          <h4>미조치 위험 {c.open.length}</h4>
          <ul className="risk-list">
            {[...c.open].sort((a, b) => a.item.createdAt.localeCompare(b.item.createdAt)).map((e) => (
              <RiskItem key={e.item.id} e={e} now={now} go={go} />
            ))}
          </ul>
        </section>
      )}
      {c.recheck.length > 0 && (
        <section className="fb-sec">
          <h4>조치함 · 재확인 기다림 {c.recheck.length}</h4>
          <ul className="risk-list">
            {c.recheck.map((e) => (
              <RiskItem key={e.item.id} e={e} now={now} go={go} />
            ))}
          </ul>
        </section>
      )}
      {c.impacts.length > 0 && (
        <section className="fb-sec">
          <h4>
            {PERIOD_LABEL[period]} 충격 감지 {c.impacts.length}건 · {c.people}명 · {c.days}일 {c.repeated && <Badge tone="warn">여러 사람에게 반복</Badge>}
          </h4>
          <p className="muted fb-kinds">
            {[...kinds].map(([k, n]) => `${k} ${n}`).join(' · ')} <Basis kind="system" />
          </p>
          <ul className="risk-list">
            {[...c.impacts].sort((a, b) => b.item.detectedAt.localeCompare(a.item.detectedAt)).map((e) => (
              <IncidentItem key={e.item.id} i={e.item} fix={e.fix} go={go} />
            ))}
          </ul>
        </section>
      )}
    </>
  );
}

export function ZoneBoardPage({ s, plan, loadedAt, now, go }: { s: SiteSnapshot; plan: SitePlan; loadedAt: number | null; now: number; go: (r: Route) => void }) {
  const [period, setPeriod] = useState<Period>('7d');
  const [pick, setPick] = useState<Pick | null>(null);
  const { columns, axis } = floorBoard(plan, s.incidents, s.risks, period, now);
  const rows = zoneBoard(plan, s.workers, s.incidents, s.risks, s.workDate);
  const attended = (name: string) => rows.find((r) => r.name === name)?.attendedNow ?? 0;

  // 먼저 볼 곳: 가장 오래 방치된 미조치 칸, 여러 사람에게 반복된 칸. 점수로 줄 세우지 않는다.
  const cells = columns.flatMap((col) => [...col.cells.values(), col.unknown].map((c) => ({ col, c })));
  const oldest = cells.filter((x) => x.c.oldestOpenAt).sort((a, b) => a.c.oldestOpenAt!.localeCompare(b.c.oldestOpenAt!))[0];
  const repeated = cells.filter((x) => x.c.repeated).sort((a, b) => b.c.impacts.length - a.c.impacts.length);
  const where = (x: { col: Column; c: Cell }) => `${x.col.name} ${x.c.floor === 0 ? '층 모름' : floorLabel(x.c.floor)}`;
  const choose = (x: { col: Column; c: Cell }) => setPick({ col: x.col.name, floor: x.c.floor === 0 ? 'unknown' : x.c.floor });
  const picked = pick ? columns.find((c) => c.name === pick.col) : undefined;

  const labels: Record<string, ZoneLabel> = {};
  rows.forEach((r) => {
    labels[r.name] = { title: r.name, lines: [`출근 ${r.attendedNow}`, ...(r.openRisks ? [`미조치 ${r.openRisks}`] : []), ...(r.activeCalls ? ['호출 중'] : [])], alert: r.activeCalls > 0 };
  });

  return (
    <>
      <PageHead
        title="동·층 현황판"
        desc="동마다 층을 쌓아, 어느 층에 고칠 위험이 오래 남았는지와 충격 감지가 여러 사람에게 반복되는지 봅니다. 점수와 사람 이름은 보여주지 않아요."
        right={<span className="live-dot">{loadedAt ? `${hhmmss(new Date(loadedAt).toISOString())} 기준` : '불러오는 중'}</span>}
      />
      {plan.zones.length === 0 ? (
        <Empty>
          동 경계가 없어요. 먼저{' '}
          <button className="link" onClick={() => go({ page: 'plan' })}>
            현장 경계
          </button>
          에서 동을 그리고 층 수를 정해 주세요.
        </Empty>
      ) : (
        <>
          <Card title="먼저 볼 곳" className="fb-first">
            <ul className="fb-first-list">
              <li>
                <span className="muted">가장 오래 방치된 미조치</span>
                {oldest ? (
                  <button className="link" onClick={() => choose(oldest)}>
                    {where(oldest)} · {elapsed(oldest.c.oldestOpenAt!, now)} 전 신고
                  </button>
                ) : (
                  <span>없음</span>
                )}
              </li>
              <li>
                <span className="muted">{PERIOD_LABEL[period]} 여러 사람에게 반복된 충격 감지</span>
                {repeated.length ? (
                  <span className="fb-links">
                    {repeated.map((x) => (
                      <button key={where(x)} className="link" onClick={() => choose(x)}>
                        {where(x)} · {x.c.impacts.length}건 · {x.c.people}명 · {x.c.days}일
                      </button>
                    ))}
                  </span>
                ) : (
                  <span>없음</span>
                )}
              </li>
            </ul>
          </Card>

          <div className="tabs">
            {(['today', '7d', '30d'] as const).map((p) => (
              <button key={p} className={period === p ? 'on' : ''} onClick={() => setPeriod(p)}>
                충격 감지 {PERIOD_LABEL[p]}
              </button>
            ))}
          </div>

          <div className="fb-layout">
            <Card className="fb-card">
              <div className="fb-scroll">
                <div className="fb">
                  <div className="fb-axis">
                    <div className="fb-head" />
                    {axis.map((f) => (
                      <div key={f} className={`fb-axis-cell${f === 1 ? ' ground' : ''}`} style={{ height: ROW }}>
                        {floorLabel(f)}
                      </div>
                    ))}
                    <div className="fb-axis-cell unknown">층 모름</div>
                  </div>
                  {columns.map((col) => (
                    <ColumnView key={col.name} col={col} axis={axis} attended={attended(col.name)} pick={pick} setPick={setPick} />
                  ))}
                </div>
              </div>
              <div className="fb-legend">
                <span>
                  <i className="sw lv1" /> 미조치 2시간 안
                </span>
                <span>
                  <i className="sw lv2" /> 하루 안
                </span>
                <span>
                  <i className="sw lv3" /> 하루 넘음
                </span>
                <span>
                  <i className="fb-rep">반복</i> 2명 이상 · 2일 이상
                </span>
                <span>
                  <i className="sw br" /> 기압 추정 범위(시스템 추정)
                </span>
              </div>
              <Note>
                색은 미조치 위험이 얼마나 오래 남았는지만 나타내요. 충격 감지 건수로는 칠하지 않아요. 층은 사람이 고른 층을 먼저 쓰고, 없으면 기압 추정 범위,
                그다음 출근 때 고른 구역 글자를 씁니다. 지난 출근 기록에는 구역이 없어 인원 대비 비율은 아직 계산하지 않아요.
              </Note>
            </Card>
            <Card title={picked && pick ? undefined : '칸을 눌러 보세요'} className="fb-detail">
              {picked && pick ? <Detail col={picked} pick={pick} period={period} now={now} go={go} /> : <p className="muted">층 칸이나 범위 괄호를 누르면 그 안의 신고·감지·호출이 보여요.</p>}
            </Card>
          </div>

          <Card title="부지" sub="동 위치를 확인하는 용도예요. 색 진하기로 숫자를 나타내지 않아요." className="map-card">
            <SiteMap plan={plan} center={s.site.center} labels={labels} height={360} tiles={s.site.id === DEMO_SITE_ID ? false : 'faint'} />
          </Card>
        </>
      )}
    </>
  );
}
