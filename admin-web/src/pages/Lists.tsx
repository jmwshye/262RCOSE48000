import { Fragment, useState, type ReactNode } from 'react';
import { KIND_LABEL } from '../data/demo';
import { elapsed, hhmm, PEER_LABEL, RESOLUTION_LABEL, RISK_CATEGORY_LABEL, RISK_STATUS_LABEL, STATUS_LABEL, TASK_LABEL } from '../format';
import type { RiskStatus, SiteSnapshot, TimelineEvent, Worker } from '../types';
import { actionError, type Act } from '../data/actions';
import { Pick, type PickOption } from '../components/Pick';
import { kstDate } from '../zoneBoard';
import { Badge, Basis, Card, Empty, Note, PageHead, type Tone } from '../components/ui';
import { statusTone } from './CallDetail';
import type { Route } from '../App';

export function CallsPage({ s, now, go }: { s: SiteSnapshot; now: number; go: (r: Route) => void }) {
  const list = [...s.incidents].sort((a, b) => b.detectedAt.localeCompare(a.detectedAt));
  const today = list.filter((i) => kstDate(i.detectedAt) === s.workDate);
  const before = list.filter((i) => kstDate(i.detectedAt) !== s.workDate);
  const rows = (items: typeof list) => (
    <div className="table-wrap">
      <table className="table clickable">
        <thead>
          <tr>
            <th>감지</th>
            <th>당사자 · 구역</th>
            <th>센서 판정 (시스템 추정)</th>
            <th>상태</th>
            <th>결과</th>
          </tr>
        </thead>
        <tbody>
          {items.map((i) => (
            <tr key={i.id} onClick={() => go({ page: 'call', id: i.id })} className={i.status !== 'closed' ? 'row-alert' : ''}>
              <td className="mono">{hhmm(i.detectedAt)}</td>
              <td>
                <b>{i.worker.name}</b> <span className="muted">{i.zone ?? '구역 미확인'}</span>
              </td>
              <td>{i.assessment ? KIND_LABEL[i.assessment.kind] : <span className="muted">{i.source === 'manual_help' ? '직접 도움 요청' : '판정 없음'}</span>}</td>
              <td>
                <Badge tone={statusTone(i)}>{STATUS_LABEL[i.status]}</Badge>
                {i.status !== 'closed' && <span className="muted"> {elapsed(i.detectedAt, now)}</span>}
              </td>
              <td>{i.resolution ? RESOLUTION_LABEL[i.resolution] : <span className="muted">—</span>}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
  return (
    <>
      <PageHead title="호출 기록" desc="충격 감지와 도움 요청. 줄을 누르면 단계별 시각과 알림 전달을 봅니다." />
      <Card title={`오늘 ${today.length}건`}>{today.length ? rows(today) : <Empty>오늘은 호출이 없어요.</Empty>}</Card>
      {before.length > 0 && <Card title="이전">{rows(before)}</Card>}
    </>
  );
}

const RISK_TONE: Record<RiskStatus, Tone> = { open: 'warn', awaiting_recheck: 'brand', resolved: 'ok' };

/** 고르는 칸은 표 칸 안이 아니라 그 줄 바로 아래 한 줄을 통째로 쓴다. 칸 너비를 밀어내지 않고, 표를 옆으로 밀어도 왼쪽에 붙어 있다. */
function PickRow({ cols, title, children }: { cols: number; title: string; children: ReactNode }) {
  return (
    <tr className="pick-line">
      <td colSpan={cols}>
        <div className="pick-box">
          <b>{title}</b>
          {children}
        </div>
      </td>
    </tr>
  );
}

/** 출근해 있는 사람을 앞에. 담당은 이 현장 사람이면 누구나 될 수 있다. */
function assigneeOptions(s: SiteSnapshot): PickOption[] {
  const on = (w: Worker) => !!w.checkedInAt && !w.checkedOutAt;
  return [...s.workers]
    .sort((a, b) => Number(on(b)) - Number(on(a)) || a.name.localeCompare(b.name))
    .map((w) => ({ value: w.userId, label: `${w.name} · ${w.occupation || '직종 없음'} · ${w.zone || '구역 없음'}${on(w) ? '' : ' (지금 현장에 없음)'}` }));
}

export function RisksPage({ s, now, act }: { s: SiteSnapshot; now: number; act: Act }) {
  const [filter, setFilter] = useState<RiskStatus | 'all'>('open');
  const [editing, setEditing] = useState<string | null>(null);
  const list = s.risks.filter((r) => filter === 'all' || r.status === filter).sort((a, b) => a.createdAt.localeCompare(b.createdAt));
  const count = (st: RiskStatus) => s.risks.filter((r) => r.status === st).length;
  return (
    <>
      <PageHead title="위험 신고 · 조치" desc="오래 기다린 것부터 봅니다. 익명 신고자는 누구인지 보여주지 않아요." />
      <div className="tabs">
        {(['open', 'awaiting_recheck', 'resolved', 'all'] as const).map((f) => (
          <button key={f} className={filter === f ? 'on' : ''} onClick={() => setFilter(f)}>
            {f === 'all' ? `전체 ${s.risks.length}` : `${RISK_STATUS_LABEL[f]} ${count(f)}`}
          </button>
        ))}
      </div>
      <Card>
        {list.length === 0 ? (
          <Empty>해당하는 신고가 없어요.</Empty>
        ) : (
          <div className="table-wrap">
            <table className="table">
              <thead>
                <tr>
                  <th>신고</th>
                  <th>위치</th>
                  <th>신고자</th>
                  <th>사진</th>
                  <th>담당 · 조치</th>
                  <th>상태</th>
                  <th className="num">경과</th>
                </tr>
              </thead>
              <tbody>
                {list.map((r) => (
                  <Fragment key={r.id}>
                  <tr className={editing === r.id ? 'row-picking' : ''}>
                    <td>
                      <b>{r.title}</b>
                      <div className="muted">
                        {RISK_CATEGORY_LABEL[r.category]}
                        {r.note ? ` · ${r.note}` : ''}
                      </div>
                    </td>
                    <td>{r.zone}</td>
                    <td>{r.anonymous ? <Badge>익명</Badge> : <span className="muted">실명</span>}</td>
                    <td>
                      <span className={r.hasBeforePhoto ? '' : 'muted'}>조치 전 {r.hasBeforePhoto ? '있음' : '없음'}</span>
                      <br />
                      <span className={r.hasAfterPhoto ? '' : 'muted'}>조치 후 {r.hasAfterPhoto ? '있음' : '없음'}</span>
                    </td>
                    <td>
                      {r.assigneeName ? `담당 ${r.assigneeName}` : <span className="muted">담당 미정</span>}
                      {r.requestedAt && r.status === 'open' && <span className="muted"> · 요청 {hhmm(r.requestedAt)}</span>}
                      {r.status === 'open' &&
                        (editing === r.id ? (
                          <span className="muted"> · 아래에서 고르는 중</span>
                        ) : (
                          <>
                            {' '}
                            <button className="link" onClick={() => setEditing(r.id)}>
                              {r.assigneeName ? '바꾸기' : '담당 지정'}
                            </button>
                          </>
                        ))}
                      {r.fixerName && <div className="muted">조치 {r.fixerName}{r.verifierName ? ` · 재확인 ${r.verifierName}` : ''}</div>}
                    </td>
                    <td>
                      <Badge tone={RISK_TONE[r.status]}>{RISK_STATUS_LABEL[r.status]}</Badge>
                    </td>
                    <td className={`num${r.status === 'open' && now - new Date(r.createdAt).getTime() > 2 * 3600_000 ? ' age-old' : ''}`}>
                      {r.status === 'resolved' ? <span className="muted">—</span> : elapsed(r.createdAt, now)}
                    </td>
                  </tr>
                  {editing === r.id && (
                    <PickRow cols={7} title={`${r.title} · 담당 정하기`}>
                      <Pick
                        options={assigneeOptions(s)}
                        initial={r.assigneeId ?? ''}
                        submit="조치 요청"
                        hint={act.demo ? '시연 데이터라 알림은 가지 않아요.' : '담당자 폰으로 조치 요청 알림이 가요.'}
                        onSubmit={(v) =>
                          act.assignRisk(r.id, v).catch((e) => {
                            throw new Error(actionError(e, 'risk'));
                          })
                        }
                        onClose={() => setEditing(null)}
                      />
                    </PickRow>
                  )}
                  </Fragment>
                ))}
              </tbody>
            </table>
          </div>
        )}
        <Note>담당은 미조치 신고에만 정해요. 재확인은 신고자나 실제 조치자가 아닌 다른 사람이 현장에서 앱으로 해요.</Note>
      </Card>
    </>
  );
}

const PEER_TONE = { pending: 'neutral', mismatch: 'danger', statement_only: 'brand', photo_confirmed: 'ok' } as const;

export function WorkersPage({ s, act }: { s: SiteSnapshot; act: Act }) {
  const byId = new Map(s.workers.map((w) => [w.userId, w]));
  const [editing, setEditing] = useState<string | null>(null);
  const F = s.site.foremanId;
  const foremanLabel = `반장${s.site.foremanName ? ` (${s.site.foremanName})` : ''}`;
  const onSite = (w: Worker) => !!w.checkedInAt && !w.checkedOutAt;
  const buddyText = (w: Worker) => {
    if (w.buddyUserId && w.buddyUserId === F) return <span>{foremanLabel}</span>;
    if (w.buddyUserId) return byId.get(w.buddyUserId)?.name ?? '—';
    if (w.userId === F) return <span className="muted">반장 본인</span>;
    return onSite(w) ? <span className="muted">반장이 확인</span> : <span className="muted">—</span>;
  };
  // 서버 규칙: 지금 출근해 있는 사람끼리, 또는 반장. 반장 본인의 짝은 바꾸지 않는다.
  const buddyOptions = (w: Worker): PickOption[] => [
    ...(F ? [{ value: F, label: `반장이 확인${s.site.foremanName ? ` (${s.site.foremanName})` : ''}` }] : []),
    ...s.workers
      .filter((x) => x.userId !== w.userId && x.userId !== F && onSite(x))
      .map((x) => {
        const cur = x.buddyUserId && x.buddyUserId !== w.userId ? (x.buddyUserId === F ? '반장' : byId.get(x.buddyUserId)?.name) : null;
        return { value: x.userId, label: `${x.name} · ${x.zone || '구역 없음'}${cur ? ` (지금 짝: ${cur})` : ''}` };
      }),
  ];
  return (
    <>
      <PageHead
        title="작업자 관리"
        desc="오늘 출근, 동료 배정, 교차 확인 상태. 작업자의 위치 이력은 보여주지 않아요."
        right={
          <div className="invite">
            초대 코드 <b>{s.site.code}</b>
          </div>
        }
      />
      <Card>
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                <th>작업자</th>
                <th>구역</th>
                <th>출근 · 퇴근</th>
                <th>동료</th>
                <th>교차 확인</th>
                <th>폰 휴대</th>
                <th>고위험 작업</th>
              </tr>
            </thead>
            <tbody>
              {s.workers.map((w) => (
                <Fragment key={w.userId}>
                <tr className={editing === w.userId ? 'row-picking' : w.checkedInAt ? '' : 'row-dim'}>
                  <td>
                    <b>{w.name}</b>
                    <div className="muted">{w.occupation}</div>
                  </td>
                  <td>{w.zone}</td>
                  <td className="mono">
                    {w.checkedInAt ? hhmm(w.checkedInAt) : '출근 전'}
                    {w.checkedOutAt && ` → ${hhmm(w.checkedOutAt)}`}
                    {w.locationStatus === 'unknown' && <div className="muted">위치 확인 안 됨</div>}
                  </td>
                  <td>
                    {buddyText(w)}
                    {onSite(w) &&
                      w.userId !== F &&
                      (editing === w.userId ? (
                        <span className="muted"> · 아래에서 고르는 중</span>
                      ) : (
                        <>
                          {' '}
                          <button className="link" onClick={() => setEditing(w.userId)}>
                            바꾸기
                          </button>
                        </>
                      ))}
                  </td>
                  <td>
                    <Badge tone={PEER_TONE[w.peerStatus]}>{PEER_LABEL[w.peerStatus]}</Badge>
                  </td>
                  <td>
                    {w.device === 'carried' ? <span>휴대</span> : w.device === 'not_carried' ? <Badge tone="warn">미휴대</Badge> : w.device === 'unverified' ? <Badge tone="warn">5분 넘게 신호 없음</Badge> : <span className="muted">—</span>}
                  </td>
                  <td>{w.highRiskTask ? <Badge tone="danger">{TASK_LABEL[w.highRiskTask]}</Badge> : <span className="muted">—</span>}</td>
                </tr>
                {editing === w.userId && (
                  <PickRow cols={7} title={`${w.name} · 동료 바꾸기`}>
                    <Pick
                      options={buddyOptions(w)}
                      initial={w.buddyUserId ?? ''}
                      submit="바꾸기"
                      hint="두 사람이 서로 짝이 되고, 원래 짝은 반장이 확인해요. 교차 확인은 새 짝과 다시 해요."
                      onSubmit={(v) =>
                        act.setBuddy(w.userId, v).catch((e) => {
                          throw new Error(actionError(e, 'buddy'));
                        })
                      }
                      onClose={() => setEditing(null)}
                    />
                  </PickRow>
                )}
                </Fragment>
              ))}
            </tbody>
          </table>
        </div>
        <Note>
          점검을 안 했다고 출근 기록을 막지 않아요. 확인 전인 사람만 따로 챙기세요. 동료는 지금 출근해 있는 사람끼리만 바꿀 수 있어요
          {act.demo ? ' (시연 데이터: 이 탭에만 반영, 알림 없음)' : ''}.
        </Note>
      </Card>
    </>
  );
}

const KIND_GROUP: Record<TimelineEvent['kind'], string> = {
  check_in: '근로',
  check_out: '근로',
  peer_check: '확인',
  incident: '호출',
  incident_update: '호출',
  dial: '호출',
  risk: '위험',
  risk_update: '위험',
  correction: '정정',
};

export function TimelinePage({ s }: { s: SiteSnapshot }) {
  const [group, setGroup] = useState<string>('전체');
  const groups = ['전체', '호출', '위험', '확인', '근로', '정정'];
  const list = s.timeline.filter((e) => group === '전체' || KIND_GROUP[e.kind] === group);
  return (
    <>
      <PageHead title="안전 타임라인" desc="기록은 지우거나 고치지 않습니다. 잘못된 것은 정정 기록을 더하고 원본은 그대로 둡니다." />
      <div className="tabs">
        {groups.map((g) => (
          <button key={g} className={group === g ? 'on' : ''} onClick={() => setGroup(g)}>
            {g}
          </button>
        ))}
      </div>
      <Card>
        {list.length === 0 ? (
          <Empty>기록이 없어요.</Empty>
        ) : (
          <ul className="tl tl-full">
            {list.map((e) => (
              <li key={e.id} className={`tl-${e.kind}`}>
                <span className="tl-time">{hhmm(e.at)}</span>
                <span className="tl-dot" />
                <div>
                  <span className="tl-group">{KIND_GROUP[e.kind]}</span> <b>{e.title}</b> <Basis kind={e.basis} />
                  <div className="muted">
                    {e.detail}
                    {e.correctionOf && ' · 원본 기록은 그대로 남아 있어요'}
                  </div>
                </div>
              </li>
            ))}
          </ul>
        )}
      </Card>
    </>
  );
}
