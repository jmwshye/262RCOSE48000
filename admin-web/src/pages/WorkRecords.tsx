import { Fragment, useEffect, useMemo, useState } from 'react';
import { canDownload, download, loadMonthly } from '../data/reportSource';
import type { Source } from '../data/store';
import { hhmm } from '../format';
import { hours, monthLabel, shiftMonth, thisMonth, won, type MonthlyReport, type WorkShift } from '../reports';
import { Badge, Card, Empty, Note, PageHead, Stat } from '../components/ui';
import { kstDate } from '../zoneBoard';

/** 오늘 출근해 아직 퇴근 전이면 빠진 기록이 아니라 근무 중이다 */
const openToday = (x: WorkShift) => !x.checkedOutAt && x.workDate === kstDate(new Date().toISOString());

export function useMonthly(source: Source, month: string) {
  const [data, setData] = useState<MonthlyReport | null>(null);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    let live = true;
    setData(null);
    setError(null);
    loadMonthly(source, month)
      .then((d) => live && setData(d))
      .catch((e) => live && setError(e instanceof Error ? e.message : String(e)));
    return () => {
      live = false;
    };
  }, [JSON.stringify(source), month]); // eslint-disable-line react-hooks/exhaustive-deps
  return { data, error };
}

export function MonthSwitch({ month, onChange }: { month: string; onChange: (m: string) => void }) {
  const now = thisMonth();
  return (
    <div className="month">
      <button className="btn-ghost" onClick={() => onChange(shiftMonth(month, -1))} aria-label="이전 달">
        ←
      </button>
      <b>{monthLabel(month)}</b>
      <button className="btn-ghost" onClick={() => onChange(shiftMonth(month, 1))} disabled={month >= now} aria-label="다음 달">
        →
      </button>
    </div>
  );
}

const dayLabel = (d: string) => {
  const w = '일월화수목금토'[new Date(`${d}T12:00:00+09:00`).getUTCDay()];
  return `${Number(d.slice(5, 7))}월 ${Number(d.slice(8))}일 (${w})`;
};

function checkBadge(s: WorkShift) {
  return s.photoConfirmed ? <Badge tone="ok">사진</Badge> : s.mutuallyChecked ? <Badge tone="brand">말로</Badge> : <Badge>없음</Badge>;
}

export function WorkRecords({ source }: { source: Source }) {
  const [month, setMonth] = useState(thisMonth());
  const { data, error } = useMonthly(source, month);
  const [view, setView] = useState<'workers' | 'day'>('workers');
  const [day, setDay] = useState<string | null>(null);
  const [person, setPerson] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [dlError, setDlError] = useState<string | null>(null);

  const days = useMemo(() => {
    if (!data) return [];
    const [y, m] = month.split('-').map(Number);
    const n = new Date(Date.UTC(y, m, 0)).getUTCDate();
    return Array.from({ length: n }, (_, k) => {
      const d = `${month}-${String(k + 1).padStart(2, '0')}`;
      return { d, count: data.shifts.filter((s) => s.workDate === d).length };
    });
  }, [data, month]);
  const maxCount = Math.max(1, ...days.map((x) => x.count));
  const lastDay = [...days].reverse().find((x) => x.count)?.d ?? null;
  const selectedDay = day && day.startsWith(month) ? day : lastDay;

  const save = async (format: 'csv' | 'pdf', userId?: string) => {
    setBusy(true);
    setDlError(null);
    try {
      await download(source, userId ? { kind: 'history', month, userId } : { kind: 'work', month }, format, data ?? undefined);
    } catch (e) {
      setDlError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  };

  const s = data?.summary;
  const working = data ? data.shifts.filter(openToday).length : 0;
  const missingOut = s ? s.incompleteShifts - working : 0;
  const outFoot = [missingOut ? `퇴근 미기록 ${missingOut}건` : '', working ? `오늘 근무 중 ${working}명` : ''].filter(Boolean).join(' · ');
  const personShifts = data && person ? data.shifts.filter((x) => x.userId === person).sort((a, b) => a.workDate.localeCompare(b.workDate)) : [];
  const dayShifts = data && selectedDay ? data.shifts.filter((x) => x.workDate === selectedDay).sort((a, b) => a.checkedInAt.localeCompare(b.checkedInAt)) : [];

  return (
    <>
      <PageHead
        title="근로 기록"
        desc="일별 출퇴근과 달마다 몇 날 일했는지. 점검을 안 했어도 출퇴근 기록은 그대로 남아요."
        right={
          <>
            <MonthSwitch month={month} onChange={(m) => (setMonth(m), setDay(null), setPerson(null))} />
            <button className="btn-ghost" disabled={busy || !data || !canDownload(source, { kind: 'work', month }, 'csv')} onClick={() => save('csv')}>
              CSV 내려받기
            </button>
            {source.kind === 'live' && (
              <button className="btn-ghost" disabled={busy || !data} onClick={() => save('pdf')}>
                PDF
              </button>
            )}
          </>
        }
      />
      {dlError && <Note tone="danger">{dlError}</Note>}
      <Note tone="warn">예상 일당은 작업자가 앱에 적은 금액을 더한 값이에요. 실제 지급액이 아닙니다.</Note>

      {error ? (
        <Note tone="danger">{error}</Note>
      ) : !data || !s ? (
        <div className="loading">불러오는 중…</div>
      ) : (
        <>
          <div className="stats">
            <Stat label="일한 사람" value={s.totalWorkers} unit="명" foot={`${monthLabel(month)} 한 번이라도 출근`} />
            <Stat label="근로일 합계" value={s.workerDays} unit="일" foot={`작업 전 점검 ${s.selfChecks}일`} />
            <Stat label="기록된 근무 시간" value={Math.round(s.workedMinutes / 60).toLocaleString()} unit="시간" foot={outFoot ? `${outFoot}은 빼고 셈` : '퇴근까지 모두 기록됨'} />
            <Stat label="예상 일당 합계" value={s.expectedWageTotal === null ? '—' : `${Math.round(s.expectedWageTotal / 10_000).toLocaleString()}`} unit={s.expectedWageTotal === null ? '' : '만 원'} foot={`실제 지급액 아님${s.missingWages ? ` · 미입력 ${s.missingWages}건 제외` : ''}`} tone="warn" />
          </div>

          <Card title="날짜별 출근 인원" sub="막대를 누르면 그날 출퇴근을 봅니다">
            {data.shifts.length === 0 ? (
              <Empty>이 달에는 출근 기록이 없어요.</Empty>
            ) : (
              <div className="days">
                {days.map((x) => (
                  <button
                    key={x.d}
                    className={`day${x.d === selectedDay && view === 'day' ? ' on' : ''}${x.count ? '' : ' none'}`}
                    disabled={!x.count}
                    onClick={() => (setDay(x.d), setView('day'), setPerson(null))}
                    title={`${dayLabel(x.d)} · ${x.count}명`}
                  >
                    <span className="bar" style={{ height: `${(x.count / maxCount) * 100}%` }} />
                    <span className="n">{x.count || ''}</span>
                    <span className="d">{Number(x.d.slice(8))}</span>
                  </button>
                ))}
              </div>
            )}
          </Card>

          <div className="tabs">
            <button className={view === 'workers' ? 'on' : ''} onClick={() => setView('workers')}>
              작업자별 {monthLabel(month)}
            </button>
            <button className={view === 'day' ? 'on' : ''} onClick={() => setView('day')} disabled={!selectedDay}>
              {selectedDay ? dayLabel(selectedDay) : '날짜 선택'}
            </button>
          </div>

          {view === 'workers' ? (
            <Card>
              {data.workers.length === 0 ? (
                <Empty>기록이 없어요.</Empty>
              ) : (
                <div className="table-wrap">
                  <table className="table clickable">
                    <thead>
                      <tr>
                        <th>작업자</th>
                        <th className="num">근로일</th>
                        <th className="num">근무 시간</th>
                        <th className="num">예상 일당 합계</th>
                        <th className="num">작업 전 점검</th>
                        <th className="num">교차 확인 (사진 · 말로)</th>
                        <th className="num">퇴근 미기록</th>
                      </tr>
                    </thead>
                    <tbody>
                      {data.workers.map((w) => {
                        const open = data.shifts.filter((x) => x.userId === w.userId && openToday(x)).length;
                        const miss = w.incompleteShifts - open;
                        return (
                        <Fragment key={w.userId}>
                          <tr onClick={() => setPerson(person === w.userId ? null : w.userId)} className={person === w.userId ? 'row-open' : ''}>
                            <td>
                              <b>{w.name}</b> <span className="muted">{person === w.userId ? '▴' : '▾'}</span>
                            </td>
                            <td className="num">{w.workerDays}일</td>
                            <td className="num">{hours(w.workedMinutes)}</td>
                            <td className="num">{w.expectedWageTotal === null ? <span className="muted">미입력</span> : won(w.expectedWageTotal)}</td>
                            <td className="num">{w.selfChecks}일</td>
                            <td className="num">
                              {w.mutualChecks}일 <span className="muted">({w.photoConfirmedChecks} · {w.statementOnlyChecks})</span>
                            </td>
                            <td className="num">
                              {miss ? <Badge tone="warn">{miss}</Badge> : <span className="muted">0</span>}
                              {open > 0 && <> <Badge tone="brand">근무 중</Badge></>}
                            </td>
                          </tr>
                          {person === w.userId && (
                            <tr className="row-detail">
                              <td colSpan={7}>
                                <div className="row-actions">
                                  <button className="btn-ghost" disabled={busy || !canDownload(source, { kind: 'history', month, userId: w.userId }, 'pdf')} onClick={() => save('pdf', w.userId)}>
                                    근로·안전 이력서 PDF
                                  </button>
                                  <span className="muted">출퇴근·작업 전 확인·사고 대응 기록과 쓸 곳의 근거 법령. 익명 위험 신고는 넣지 않아요.</span>
                                </div>
                                <ShiftTable shifts={personShifts} by="date" />
                              </td>
                            </tr>
                          )}
                        </Fragment>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              )}
            </Card>
          ) : (
            <Card title={selectedDay ? `${dayLabel(selectedDay)} · ${dayShifts.length}명` : ''}>
              {dayShifts.length ? <ShiftTable shifts={dayShifts} by="person" /> : <Empty>이날은 출근 기록이 없어요.</Empty>}
            </Card>
          )}

          {data.dataGaps.length > 0 && (
            <Card title="합계에서 빠진 것">
              <ul className="gaps">
                {data.dataGaps.map((g) => (
                  <li key={g}>{g}</li>
                ))}
              </ul>
            </Card>
          )}
        </>
      )}
    </>
  );
}

function ShiftTable({ shifts, by }: { shifts: WorkShift[]; by: 'date' | 'person' }) {
  return (
    <div className="table-wrap">
      <table className="table compact">
        <thead>
          <tr>
            <th>{by === 'date' ? '날짜' : '작업자'}</th>
            <th>{by === 'date' ? '구역' : '직종 · 구역'}</th>
            <th>출근</th>
            <th>퇴근</th>
            <th className="num">근무</th>
            <th className="num">예상 일당</th>
            <th>작업 전 점검</th>
            <th>교차 확인</th>
          </tr>
        </thead>
        <tbody>
          {shifts.map((x) => (
            <tr key={x.id}>
              <td>{by === 'date' ? dayLabel(x.workDate) : <b>{x.name}</b>}</td>
              <td className="muted">{by === 'date' ? x.zone : `${x.occupation} · ${x.zone}`}</td>
              <td className="mono">{hhmm(x.checkedInAt)}</td>
              <td className="mono">{x.checkedOutAt ? hhmm(x.checkedOutAt) : openToday(x) ? <Badge tone="brand">근무 중</Badge> : <Badge tone="warn">미기록</Badge>}</td>
              <td className="num">{x.workedMinutes === null ? <span className="muted">—</span> : hours(x.workedMinutes)}</td>
              <td className="num">{x.expectedWage === null ? <span className="muted">미입력</span> : won(x.expectedWage)}</td>
              <td>{x.safetyCheckAt ? hhmm(x.safetyCheckAt) : <span className="muted">안 함</span>}</td>
              <td>{checkBadge(x)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
