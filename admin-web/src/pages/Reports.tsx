import { useEffect, useState } from 'react';
import { OBS_LABEL } from '../data/demo';
import { canDownload, download, loadIncidentList, loadIncidentReport, type DownloadKind } from '../data/reportSource';
import type { Source } from '../data/store';
import { gapSec, hhmm, hhmmss, RESOLUTION_LABEL, ROLE_LABEL, secText, STATUS_LABEL } from '../format';
import { DISCLAIMER, hours, monthLabel, thisMonth, won, type IncidentListItem, type IncidentReport } from '../reports';
import type { IncidentStatus } from '../types';
import { Badge, Basis, Card, Empty, Note, PageHead } from '../components/ui';
import { MonthSwitch, useMonthly } from './WorkRecords';

const pct = (a: number, b: number) => (b ? `${Math.round((a / b) * 100)}%` : '—');

const PPE_LABEL = {
  photo_confirmed: ['사진으로 확인', 'ok'],
  statement_only: ['말로만 확인', 'brand'],
  mismatch: ['보호구 불일치', 'danger'],
  incomplete: ['확인 기록 부족', 'warn'],
} as const;

const EVIDENCE_LABEL = { photo: '사진', statement: '진술', missing_check: '확인 기록 없음', missing_photo: '사진 없음' } as const;

export function Reports({ source }: { source: Source }) {
  const [month, setMonth] = useState(thisMonth());
  const { data, error } = useMonthly(source, month);
  const [incidents, setIncidents] = useState<IncidentListItem[] | null>(null);
  const [selected, setSelected] = useState<string | null>(null);
  const [report, setReport] = useState<IncidentReport | null>(null);
  const [reportError, setReportError] = useState<string | null>(null);
  const [dl, setDl] = useState<{ busy: boolean; error: string | null }>({ busy: false, error: null });
  const key = JSON.stringify(source);

  useEffect(() => {
    let live = true;
    setIncidents(null);
    setSelected(null);
    loadIncidentList(source, month)
      .then((l) => live && setIncidents(l))
      .catch(() => live && setIncidents([]));
    return () => {
      live = false;
    };
  }, [key, month]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (!selected) return setReport(null);
    let live = true;
    setReport(null);
    setReportError(null);
    loadIncidentReport(source, selected, month)
      .then((r) => live && setReport(r))
      .catch((e) => live && setReportError(e instanceof Error ? e.message : String(e)));
    return () => {
      live = false;
    };
  }, [selected, key, month]); // eslint-disable-line react-hooks/exhaustive-deps

  const save = async (d: DownloadKind, format: 'csv' | 'pdf') => {
    setDl({ busy: true, error: null });
    try {
      await download(source, d, format, data ?? undefined);
      setDl({ busy: false, error: null });
    } catch (e) {
      setDl({ busy: false, error: e instanceof Error ? e.message : String(e) });
    }
  };
  const btn = (label: string, d: DownloadKind, format: 'csv' | 'pdf') => {
    const ok = canDownload(source, d, format);
    return (
      <button className="btn-ghost" disabled={dl.busy || !ok} title={ok ? '' : '시연 데이터는 서버가 만드는 PDF가 없어요. 서버에 연결하면 받을 수 있어요.'} onClick={() => save(d, format)}>
        {label}
      </button>
    );
  };

  const s = data?.summary;
  const calls = incidents ?? [];
  const selfClosed = calls.filter((c) => c.status === 'closed').length;

  return (
    <>
      <PageHead title="보고서" desc="월간 집계와 사고 경위 보고서. 기록을 정리한 것이고 법적 판단이 아니에요." right={<MonthSwitch month={month} onChange={(m) => setMonth(m)} />} />
      {dl.error && <Note tone="danger">{dl.error}</Note>}

      <Card
        title={`${monthLabel(month)} 월간 집계`}
        sub="근로일 기준. 사람이 남긴 기록과 서버가 자동으로 남긴 기록을 셉니다."
        action={
          <div className="row-actions">
            {btn('PDF', { kind: 'monthly', month }, 'pdf')}
            {btn('집계 CSV', { kind: 'monthly', month }, 'csv')}
            {btn('근로 기록 CSV', { kind: 'work', month }, 'csv')}
          </div>
        }
      >
        {error ? (
          <Note tone="danger">{error}</Note>
        ) : !s ? (
          <div className="loading">불러오는 중…</div>
        ) : (
          <>
            <div className="report-grid">
              <div>
                <span>일한 사람 · 근로일</span>
                <b>
                  {s.totalWorkers}명 · {s.workerDays}일
                </b>
              </div>
              <div>
                <span>기록된 근무 시간</span>
                <b>{hours(s.workedMinutes)}</b>
                {s.incompleteShifts > 0 && <small>퇴근 전·미기록 {s.incompleteShifts}건 제외</small>}
              </div>
              <div>
                <span>작업 전 점검</span>
                <b>{pct(s.selfChecks, s.workerDays)}</b>
                <small>
                  {s.selfChecks} / {s.workerDays}일
                </small>
              </div>
              <div>
                <span>동료 교차 확인</span>
                <b>{pct(s.mutualChecks, s.workerDays)}</b>
                <small>
                  사진 {s.photoConfirmedChecks} · 말로 {s.statementOnlyChecks}
                </small>
              </div>
              <div>
                <span>호출</span>
                <b>{incidents ? `${calls.length}건` : '…'}</b>
                <small>끝난 것 {selfClosed}건</small>
              </div>
              <div>
                <span>예상 일당 합계</span>
                <b>{won(s.expectedWageTotal)}</b>
                <small>실제 지급액 아님{s.missingWages ? ` · 미입력 ${s.missingWages}건 제외` : ''}</small>
              </div>
            </div>
            <div className="ratio">
              <i className="r-photo" style={{ width: pct(s.photoConfirmedChecks, s.workerDays) }} />
              <i className="r-statement" style={{ width: pct(s.statementOnlyChecks, s.workerDays) }} />
            </div>
            <p className="fine">
              교차 확인 막대: <span className="key r-photo" /> 사진 <span className="key r-statement" /> 말로 <span className="key r-none" /> 확인 없음
              {data && data.summary.pendingCorrections > 0 && ` · 정정 요청 대기 ${data.summary.pendingCorrections}건`}
            </p>
            {data && data.dataGaps.length > 0 && (
              <ul className="gaps">
                {data.dataGaps.map((g) => (
                  <li key={g}>{g}</li>
                ))}
              </ul>
            )}
          </>
        )}
      </Card>

      <div className="grid-report">
        <Card title="사고 경위 보고서" sub={`${monthLabel(month)} 호출 ${calls.length}건`}>
          {incidents === null ? (
            <div className="loading">불러오는 중…</div>
          ) : calls.length === 0 ? (
            <Empty>이 달에는 호출이 없어요.</Empty>
          ) : (
            <ul className="inc-list">
              {calls.map((c) => (
                <li key={c.id}>
                  <button className={selected === c.id ? 'on' : ''} onClick={() => setSelected(c.id)}>
                    <span className="mono">
                      {Number(c.createdAt && new Date(new Date(c.createdAt).getTime() + 9 * 3600_000).toISOString().slice(8, 10))}일 {hhmm(c.createdAt)}
                    </span>
                    <b>{c.workerName}</b>
                    <span className="muted">{c.zone ?? '구역 미확인'}</span>
                    <Badge tone={c.status === 'closed' ? 'neutral' : 'danger'}>{STATUS_LABEL[c.status as IncidentStatus] ?? c.status}</Badge>
                  </button>
                </li>
              ))}
            </ul>
          )}
        </Card>

        <div>
          {!selected ? (
            <Card>
              <Empty>왼쪽에서 호출을 고르면 경위 보고서를 봅니다.</Empty>
            </Card>
          ) : reportError ? (
            <Note tone="danger">{reportError}</Note>
          ) : !report ? (
            <Card>
              <div className="loading">불러오는 중…</div>
            </Card>
          ) : (
            <IncidentReportView r={report} pdf={btn('PDF 내려받기', { kind: 'incident', id: report.id }, 'pdf')} />
          )}
        </div>
      </div>
    </>
  );
}

function IncidentReportView({ r, pdf }: { r: IncidentReport; pdf: React.ReactNode }) {
  const steps: { at: string | null; label: string; basis: 'system' | 'person' | 'auto'; note?: string }[] = [
    { at: r.createdAt, label: r.source === 'manual_help' ? '도움 요청' : '충격 감지', basis: r.source === 'manual_help' ? 'person' : 'system', note: r.peakG ? `최대 ${r.peakG.toFixed(1)}g` : undefined },
    { at: r.workerRespondedAt, label: r.workerResponse === 'okay' ? '본인 응답 “괜찮아요”' : '본인 응답 “도와주세요”', basis: 'person' },
    { at: r.escalatedAt, label: '동료·반장 호출', basis: 'auto' },
    { at: r.acceptedAt, label: '동료 수락', basis: 'person' },
    { at: r.arrivedAt, label: '현장 도착', basis: 'person' },
    { at: r.observedAt, label: `상태 확인 · ${r.observation ? OBS_LABEL[r.observation] ?? r.observation : ''}`, basis: 'person' },
    ...r.dialerOpenedAt.map((at) => ({ at, label: '119 전화 화면 열림', basis: 'person' as const, note: '통화·신고 여부는 기록하지 않음' })),
    { at: r.closedAt, label: `종료 · ${r.resolution ? RESOLUTION_LABEL[r.resolution] ?? r.resolution : ''}`, basis: 'person' },
  ];
  const shown = steps.filter((x) => x.at).sort((a, b) => a.at!.localeCompare(b.at!));
  const ppe = r.ppe ? PPE_LABEL[r.ppe.status] : null;

  return (
    <Card
      className="report"
      title={`사고 경위 · ${r.workerName}`}
      sub={`${r.siteName} · ${r.zone ?? '구역 미확인'}${r.occupation ? ` · ${r.occupation}` : ''} · 근무일 ${r.workDate}`}
      action={pdf}
    >
      <div className="disclaimer">{r.disclaimer || DISCLAIMER}</div>

      <h3 className="sec">경과</h3>
      <ol className="report-steps">
        {shown.map((x, k) => (
          <li key={k}>
            <span className="mono">{hhmmss(x.at)}</span>
            <span>
              {x.label} <Basis kind={x.basis} />
              {x.note && <small className="muted"> {x.note}</small>}
            </span>
            <span className="muted">{k > 0 ? `+${secText(gapSec(r.createdAt, x.at))}` : ''}</span>
          </li>
        ))}
      </ol>

      <h3 className="sec">호출한 사람</h3>
      {r.recipients.length === 0 ? (
        <p className="muted">호출하지 않았어요{r.workerResponse === 'okay' ? ' (본인이 15초 안에 응답).' : '.'}</p>
      ) : (
        <table className="table compact">
          <thead>
            <tr>
              <th>받는 사람</th>
              <th>폰 수신</th>
              <th>열람</th>
              <th>응답</th>
            </tr>
          </thead>
          <tbody>
            {r.recipients.map((x, k) => (
              <tr key={k}>
                <td>
                  {x.name} <span className="muted">{ROLE_LABEL[x.role as keyof typeof ROLE_LABEL] ?? x.role}</span>
                </td>
                <td>{x.receivedAt ? `+${secText(gapSec(x.requestedAt, x.receivedAt))}` : <span className="muted">기록 없음</span>}</td>
                <td>{x.openedAt ? `+${secText(gapSec(x.requestedAt, x.openedAt))}` : <span className="muted">—</span>}</td>
                <td>{x.acceptedAt ? <Badge tone="ok">수락</Badge> : x.declinedAt ? <Badge>거절</Badge> : <span className="muted">응답 없음</span>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      <h3 className="sec">사고 전 보호구 교차 확인</h3>
      {ppe && r.ppe ? (
        <>
          <p>
            <Badge tone={ppe[1]}>{ppe[0]}</Badge> {r.ppe.completedAt && <span className="muted">완료 {hhmm(r.ppe.completedAt)}</span>}
          </p>
          {r.ppe.checks.length > 0 && (
            <ul className="checks">
              {r.ppe.checks.map((c, k) => (
                <li key={k}>
                  {c.photographer} → {c.subject} · {c.outcome === 'checked' ? '확인' : '불일치'} · {EVIDENCE_LABEL[c.evidence]} <span className="muted">{hhmm(c.at)}</span>
                </li>
              ))}
            </ul>
          )}
        </>
      ) : (
        <p className="muted">증빙 정보가 없어요.</p>
      )}

      <h3 className="sec">기록이 비어 있는 곳</h3>
      {r.dataGaps.length ? (
        <ul className="gaps">
          {r.dataGaps.map((g) => (
            <li key={g}>{g}</li>
          ))}
        </ul>
      ) : (
        <p className="muted">없음</p>
      )}
      <p className="fine">
        원본 기록 {r.eventCount}건 기준 · 원시 센서 값과 GPS 좌표는 보고서에 넣지 않아요 · {hhmm(r.generatedAt)} 작성
        {r.hasScenePhoto && ' · 현장 사진 1장(PDF에 포함)'}
      </p>
    </Card>
  );
}
