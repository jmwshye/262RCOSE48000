import { KIND_LABEL } from '../data/demo';
import { elapsed, hhmm, longDate, RISK_CATEGORY_LABEL, STATUS_LABEL } from '../format';
import type { SitePlan, SiteSnapshot } from '../types';
import { kstDate, zoneBoard } from '../zoneBoard';
import { Badge, Basis, Card, Empty, PageHead } from '../components/ui';
import { CallSteps } from './CallDetail';
import type { Route } from '../App';

export function Dashboard({ s, plan, now, go }: { s: SiteSnapshot; plan: SitePlan; now: number; go: (r: Route) => void }) {
  const active = s.incidents.filter((i) => i.status !== 'closed');
  // 충격 감지와 직접 도움 요청을 함께 센다. 호출 목록과 숫자가 같아야 한다.
  const today = s.incidents.filter((i) => kstDate(i.detectedAt) === s.workDate);
  const impacts = today.filter((i) => i.source === 'abnormal_movement').length;
  const working = s.workers.filter((w) => w.checkedInAt && !w.checkedOutAt).length;
  const rows = zoneBoard(plan, s.workers, s.incidents, s.risks, s.workDate);
  const openRisks = s.risks.filter((r) => r.status === 'open').sort((a, b) => a.createdAt.localeCompare(b.createdAt));
  const c = s.counts;

  return (
    <>
      <PageHead title="현장 대시보드" desc={`${longDate(now)} · ${s.site.name} · 현장 코드 ${s.site.code}`} />

      {/* 12/12 개편: 화면에서 가장 먼저 읽히는 것 하나. 호출이 있으면 "지금 대응할 것", 없으면 조용한 한 줄. */}
      {active.length > 0 ? (
        <h2 className="focus-label">지금 대응할 것 · {active.length}건</h2>
      ) : (
        <section className="calm" aria-live="polite">
          <h2>지금 진행 중인 호출이 없어요</h2>
          <p>
            현장에 {working}명 · 동료 교차 확인 {c.crossChecked}/{c.attended}명 · 미조치 위험 {c.openRisks}건
          </p>
        </section>
      )}

      {active.map((i) => (
        <button key={i.id} className="alert-call" onClick={() => go({ page: 'call', id: i.id })}>
          <div className="alert-top">
            <span className="pulse" />
            <b>{STATUS_LABEL[i.status]}</b>
            <span>
              {i.worker.name} · {i.zone ?? '구역 미확인'}
            </span>
            <span className="alert-time">{elapsed(i.detectedAt, now)} 경과</span>
            {i.assessment && (
              <span className="alert-kind">
                <Basis kind="system" /> {KIND_LABEL[i.assessment.kind]}
              </span>
            )}
            <span className="alert-go">상세 보기 →</span>
          </div>
          <CallSteps i={i} now={now} />
        </button>
      ))}

      {/* 숫자 카드 네 장 대신 한 줄 요약. 호출이 있을 때는 위 판이 중심이고, 이 줄은 참고로만 읽힌다. */}
      <dl className="summary-line">
        <div>
          <dt>지금 현장에</dt>
          <dd>
            {working}명 <span>등록 {c.members}명 · 오늘 출근 {c.attended}명</span>
          </dd>
        </div>
        <div>
          <dt>동료 교차 확인</dt>
          <dd>
            {c.crossChecked}명{' '}
            <span>
              사진 {c.photoConfirmed} · 말로 {c.crossChecked - c.photoConfirmed}
              {c.attended - c.crossChecked > 0 ? ` · ${c.attended - c.crossChecked}명 확인 전` : ''}
            </span>
          </dd>
        </div>
        <div className={c.openRisks ? 'warn' : ''}>
          <dt>미조치 위험</dt>
          <dd>
            {c.openRisks}건 <span>{openRisks[0] ? `가장 오래된 것 ${elapsed(openRisks[0].createdAt, now)}` : '없음'}</span>
          </dd>
        </div>
        <div>
          <dt>오늘 안전 호출</dt>
          <dd>
            {today.length}건 <span>충격 감지 {impacts} · 도움 요청 {today.length - impacts}</span>
          </dd>
        </div>
      </dl>

      <h2 className="section-label">{active.length ? '호출이 끝나면 볼 것' : '오늘 볼 것'}</h2>
      <div className="grid-main">
        <Card title="동(구역)별 지금" sub="이름 없이 숫자만" action={<button className="btn-ghost" onClick={() => go({ page: 'zones' })}>현황판 →</button>}>
          {rows.length === 0 ? (
            <Empty>
              동 경계가 아직 없어요.{' '}
              <button className="link" onClick={() => go({ page: 'plan' })}>
                현장 경계에서 그리기
              </button>
            </Empty>
          ) : (
            <div className="table-wrap"><table className="table compact">
              <thead>
                <tr>
                  <th>동</th>
                  <th className="num">출근</th>
                  <th className="num">충격 감지</th>
                  <th className="num">호출 중</th>
                  <th className="num">미조치 위험</th>
                </tr>
              </thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.name} className={r.activeCalls ? 'row-alert' : ''}>
                    <td>{r.name}</td>
                    <td className="num">{r.attendedNow}</td>
                    <td className="num">{r.impactTotal || <span className="muted">0</span>}</td>
                    <td className="num">{r.activeCalls ? <Badge tone="danger">{r.activeCalls}</Badge> : <span className="muted">0</span>}</td>
                    <td className="num">{r.openRisks ? <Badge tone="warn">{r.openRisks}</Badge> : <span className="muted">0</span>}</td>
                  </tr>
                ))}
              </tbody>
            </table></div>
          )}
        </Card>

        <Card title="오래 기다린 위험" sub="신고된 지 오래된 것부터" action={<button className="btn-ghost" onClick={() => go({ page: 'risks' })}>전체 →</button>}>
          {openRisks.length === 0 ? (
            <Empty>미조치 위험이 없어요.</Empty>
          ) : (
            <ul className="risk-list">
              {openRisks.slice(0, 4).map((r) => (
                <li key={r.id}>
                  <div>
                    <b>{r.title}</b>
                    <span className="muted">
                      {r.zone} · {RISK_CATEGORY_LABEL[r.category]}
                      {r.anonymous ? ' · 익명 신고' : ''}
                    </span>
                  </div>
                  <span className={`age${now - new Date(r.createdAt).getTime() > 2 * 3600_000 ? ' age-old' : ''}`}>{elapsed(r.createdAt, now)}</span>
                </li>
              ))}
            </ul>
          )}
        </Card>

        <Card title="오늘 기록" sub="원본은 고치지 않고 정정만 더합니다" action={<button className="btn-ghost" onClick={() => go({ page: 'timeline' })}>타임라인 →</button>} className="span-2">
          <ul className="tl">
            {s.timeline.slice(0, 7).map((e) => (
              <li key={e.id} className={`tl-${e.kind}`}>
                <span className="tl-time">{hhmm(e.at)}</span>
                <span className="tl-dot" />
                <div>
                  <b>{e.title}</b> <Basis kind={e.basis} />
                  <div className="muted">{e.detail}</div>
                </div>
              </li>
            ))}
          </ul>
        </Card>
      </div>
    </>
  );
}
