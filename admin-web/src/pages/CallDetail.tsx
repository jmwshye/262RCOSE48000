import { useState } from 'react';
import { actionError, type Act } from '../data/actions';
import { KIND_LABEL, OBS_LABEL } from '../data/demo';
import { elapsed, gapSec, hhmm, hhmmss, RESOLUTION_LABEL, ROLE_LABEL, secText, STATUS_LABEL } from '../format';
import { callSteps } from '../callSteps';
import { heightContradictsFloor, kmaHeightText } from '../kmaHeight';
import type { Incident } from '../types';
import { Badge, Basis, Card, Empty, Note, PageHead } from '../components/ui';

export function statusTone(i: Incident) {
  if (i.status === 'closed') return 'neutral' as const;
  if (i.status === 'unanswered') return 'danger' as const;
  if (i.status === 'arrived') return 'ok' as const;
  return 'danger' as const;
}

export function CallSteps({ i, now }: { i: Incident; now: number }) {
  const list = callSteps(i);
  const current = list.findIndex((s) => !s.at);
  // 본인 응답으로 끝난 호출은 호출 단계가 없다
  const skipped = i.status === 'closed' && i.resolution === 'false_alarm';
  return (
    <ol className="steps">
      {list.map((s, k) => {
        const done = !!s.at;
        const live = !done && k === current && i.status !== 'closed';
        const skip = skipped && !done && s.key !== 'detect' && s.key !== 'self';
        return (
          <li key={s.key} className={`step${done ? ' done' : ''}${live ? ' live' : ''}${skip ? ' skip' : ''}`}>
            <span className="dot" />
            <span className="step-label">{s.label}</span>
            <span className="step-time">{done ? hhmmss(s.at) : live ? `${elapsed(list[Math.max(0, k - 1)].at ?? i.detectedAt, now)} 째` : skip ? '해당 없음' : '—'}</span>
            {done && k > 0 && <span className="step-gap">감지 후 +{secText(gapSec(i.detectedAt, s.at))}</span>}
            {s.note && <span className="step-note">{s.note}</span>}
          </li>
        );
      })}
    </ol>
  );
}

export function AssessmentBox({ i }: { i: Incident }) {
  const a = i.assessment;
  if (!a) {
    return (
      <div className="assess assess-none">
        <Basis kind="system" />
        <p>판정 정보가 없어요. {i.source === 'manual_help' ? '직접 도움 요청이라 센서 판정이 없어요.' : '서버가 판정 칸을 받기 전이에요.'}</p>
      </div>
    );
  }
  const range = a.dropFromM !== undefined && a.dropToM !== undefined ? `약 ${a.dropFromM}~${a.dropToM}m` : null;
  return (
    <div className={`assess assess-${a.kind}`}>
      <div className="assess-head">
        <Basis kind="system" />
        <span className="muted">v1 · 센서 규칙</span>
      </div>
      <div className="assess-kind">{KIND_LABEL[a.kind]}</div>
      {range && <div className="assess-range">떨어진 높이 {range} <span className="muted">(기압 기준, 범위로만 표시)</span></div>}
      <ul className="reasons">
        {a.reasons.map((r) => (
          <li key={r}>{r}</li>
        ))}
      </ul>
      <p className="fine">판정은 사고 확정이 아니에요. 판정과 관계없이 호출은 그대로 진행해요.</p>
    </div>
  );
}

/** 응답 없음일 때만. 알림을 못 봤을 수 있으니 거절하지 않은 사람에게 다시 보낸다. 직접 확인을 늦추지 않게 안내를 함께 둔다. */
function RetryBox({ i, act }: { i: Incident; act: Act }) {
  const [step, setStep] = useState<'idle' | 'confirm' | 'busy' | 'done'>('idle');
  const [error, setError] = useState<string | null>(null);
  const again = i.recipients.filter((r) => !r.declinedAt && !r.acceptedAt);
  const send = async () => {
    setStep('busy');
    setError(null);
    try {
      await act.retryCall(i.id);
      setStep('done');
    } catch (e) {
      setError(actionError(e, 'retry'));
      setStep('idle');
    }
  };
  return (
    <div className="retry">
      {step === 'confirm' || step === 'busy' ? (
        <>
          <p>
            <b>{again.map((r) => r.name).join(', ') || '거절하지 않은 사람'}</b>에게 알림을 다시 보냅니다. 거절한 사람은 빼요.
            {act.demo && ' 시연 데이터라 실제 알림은 가지 않아요.'}
          </p>
          <div className="retry-actions">
            <button className="btn btn-danger" onClick={send} disabled={step === 'busy'}>
              {step === 'busy' ? '보내는 중…' : '다시 호출하기'}
            </button>
            <button className="link" onClick={() => setStep('idle')} disabled={step === 'busy'}>
              취소
            </button>
          </div>
        </>
      ) : (
        <div className="retry-actions">
          <button className="btn-ghost" onClick={() => setStep('confirm')}>
            다시 호출
          </button>
          <span className="muted">{step === 'done' ? '다시 보냈어요. 기다리지 말고 직접 확인도 함께 하세요.' : '알림을 못 봤을 수 있어요. 다시 부르는 동안에도 직접 확인은 계속하세요.'}</span>
        </div>
      )}
      {error && <p className="pick-err">{error}</p>}
    </div>
  );
}

export function CallDetail({ i, now, onBack, act }: { i: Incident | undefined; now: number; onBack: () => void; act: Act }) {
  if (!i) {
    return (
      <>
        <PageHead title="호출 상세" />
        <Empty>
          이 호출을 찾지 못했어요. 종료된 호출은 서버가 상세 위치를 지워요.{' '}
          <button className="link" onClick={onBack}>
            호출 목록으로
          </button>
        </Empty>
      </>
    );
  }
  const open = i.status !== 'closed';
  const accepted = i.recipients.find((r) => r.acceptedAt);
  return (
    <>
      <PageHead
        eyebrow={
          <button className="link" onClick={onBack}>
            ← 호출 목록
          </button>
        }
        title={`${i.worker.name} · ${i.zone ?? '구역 미확인'}`}
        desc={`${hhmmss(i.detectedAt)} ${i.source === 'manual_help' ? '도움 요청' : '충격 감지'}${open ? ` · ${elapsed(i.detectedAt, now)} 경과` : ''}`}
        right={<Badge tone={statusTone(i)}>{STATUS_LABEL[i.status]}</Badge>}
      />

      {i.status === 'unanswered' && (
        <>
          <Note tone="danger">
            수락한 사람이 없어요. 추가로 부를 동료도 없어요. 반장이 직접 연락하거나 가서 확인하세요. 위급하면 119에 전화하세요.
          </Note>
          <RetryBox i={i} act={act} />
        </>
      )}

      <Card title="진행" sub="각 단계의 시각과 감지 뒤 걸린 시간">
        <CallSteps i={i} now={now} />
      </Card>

      <div className="grid-2">
        <Card title="센서 판정" sub="시스템 추정. 사람이 확인한 내용과 따로 둡니다.">
          <AssessmentBox i={i} />
          {i.peakG !== null && <p className="fine">최대 충격 {i.peakG.toFixed(1)}g</p>}
          {kmaHeightText(i.height) && <p className="fine">사고 폰 높이: {kmaHeightText(i.height)} · 기상청 기압으로 본 범위</p>}
          {heightContradictsFloor(i.height, i.zone) && <p className="fine warn-text">구역 층과 맞지 않아요. 날씨 변화나 기압계 오차일 수 있어 찾아가는 동료 앱에는 숫자 대신 '확인 필요'로 보여요.</p>}
        </Card>
        <Card title="사람 확인" sub="당사자와 도착한 동료가 남긴 기록">
          <dl className="facts">
            <dt>본인 응답</dt>
            <dd>{i.workerResponse === 'okay' ? `괜찮아요 · ${hhmmss(i.workerRespondedAt)}` : i.workerResponse === 'help_needed' ? `도와주세요 · ${hhmmss(i.workerRespondedAt)}` : '응답 없음'}</dd>
            <dt>수락</dt>
            <dd>{accepted ? `${accepted.name} (${ROLE_LABEL[accepted.role]}) · ${hhmmss(accepted.acceptedAt)}` : '아직 없음'}</dd>
            <dt>도착</dt>
            <dd>{i.arrivedAt ? hhmmss(i.arrivedAt) : '—'}</dd>
            <dt>상태</dt>
            <dd>{i.observation ? <Badge tone={i.observation === 'unconscious' || i.observation === 'immobile' ? 'danger' : 'ok'}>{OBS_LABEL[i.observation]}</Badge> : '—'}</dd>
            <dt>119 전화 화면</dt>
            <dd>{i.dialOpenedAt ? `${hhmmss(i.dialOpenedAt)}에 열림 · 통화·신고 여부는 알 수 없어요` : '열지 않음'}</dd>
            <dt>종료</dt>
            <dd>{i.closedAt ? `${RESOLUTION_LABEL[i.resolution ?? ''] ?? '종료'} · ${hhmm(i.closedAt)}` : '진행 중'}</dd>
          </dl>
        </Card>
      </div>

      <Card title="알림 전달" sub="서버 요청 → 알림 서버 접수 → 폰 수신 → 열람 → 수락. 숫자는 호출 요청 뒤 걸린 시간입니다.">
        {i.recipients.length === 0 ? (
          <Empty>{i.resolution === 'false_alarm' ? '본인이 15초 안에 응답해 아무도 부르지 않았어요.' : '호출한 사람이 없어요.'}</Empty>
        ) : (
          <div className="table-wrap">
            <table className="table">
              <thead>
                <tr>
                  <th>받는 사람</th>
                  <th>요청</th>
                  <th>접수</th>
                  <th>폰 수신</th>
                  <th>열람</th>
                  <th>응답</th>
                </tr>
              </thead>
              <tbody>
                {i.recipients.map((r) => {
                  const cell = (at: string | null, slow: number) => {
                    const g = gapSec(r.requestedAt, at);
                    return <td className={g !== null && g > slow ? 'slow' : ''}>{at ? `+${secText(g)}` : <span className="muted">—</span>}</td>;
                  };
                  return (
                    <tr key={r.userId}>
                      <td>
                        <b>{r.name}</b> <span className="muted">{ROLE_LABEL[r.role]}</span>
                      </td>
                      <td className="mono">{hhmmss(r.requestedAt)}</td>
                      {r.delivery === 'unavailable' && !r.sentAt ? (
                        <td>
                          <Badge tone="warn">푸시 보내지 못함</Badge>
                        </td>
                      ) : (
                        cell(r.sentAt, 3)
                      )}
                      {cell(r.receivedAt, 10)}
                      {cell(r.openedAt, 30)}
                      <td>{r.acceptedAt ? <Badge tone="ok">수락 +{secText(gapSec(r.requestedAt, r.acceptedAt))}</Badge> : r.declinedAt ? <Badge>거절</Badge> : <span className="muted">{i.closedAt ? '응답 없음' : '대기'}</span>}</td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
        <p className="fine">노란 칸은 늦은 단계(접수 3초, 수신 10초, 열람 30초 넘음)입니다. 시연 데이터의 시간은 현장 성능이 아닙니다.</p>
      </Card>
    </>
  );
}
