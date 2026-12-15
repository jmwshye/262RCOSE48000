import { useEffect, useMemo, useState } from 'react';
import { areaM2, clockwise, contains, selfIntersects } from '../geo';
import { hhmm } from '../format';
import type { LatLng, Site, SitePlan, Zone } from '../types';
import { SiteMap } from '../components/SiteMap';
import { Badge, Card, Note, PageHead } from '../components/ui';

type Editing = { target: 'boundary' } | { target: 'zone'; id: string | null; name: string };

/** 층 정보 입력값. 비우면 정하지 않은 것(현황판은 기록에 나온 층만 그림) */
function num(v: string, min: number, max: number, int = true): number | undefined {
  if (v.trim() === '') return undefined;
  const n = Number(v);
  if (!Number.isFinite(n) || (int && !Number.isInteger(n))) return undefined;
  return Math.min(max, Math.max(min, n));
}

const floorsText = (z: Zone) => (z.floorsAbove ? `지상 ${z.floorsAbove}${z.floorsBelow ? ` · 지하 ${z.floorsBelow}` : ''}${z.floorHeightM ? ` · 층 높이 ${z.floorHeightM}m` : ''}` : '층 수 미정');

const fmtArea = (m2: number) => (m2 >= 10_000 ? `${(m2 / 10_000).toFixed(2)} ha` : `${Math.round(m2).toLocaleString()} m²`);

export function SitePlanEditor({ site, saved, onSave, isDemo }: { site: Site; saved: SitePlan; onSave: (p: SitePlan | null) => void; isDemo: boolean }) {
  const [plan, setPlan] = useState<SitePlan>(saved);
  const [editing, setEditing] = useState<Editing | null>(null);
  const [points, setPoints] = useState<LatLng[]>([]);
  const [selected, setSelected] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  useEffect(() => setPlan(saved), [saved]);

  const selectedZone = plan.zones.find((z) => z.id === selected);
  const setZone = (id: string, patch: Partial<Zone>) => setPlan({ ...plan, zones: plan.zones.map((z) => (z.id === id ? { ...z, ...patch } : z)) });
  const dirty = JSON.stringify(plan) !== JSON.stringify(saved);
  const problems = useMemo(() => check(plan), [plan]);

  const start = (e: Editing, initial: LatLng[] = []) => {
    setEditing(e);
    setPoints(initial);
    setMessage(null);
  };
  const finish = () => {
    if (!editing || points.length < 3) return;
    if (selfIntersects(points)) {
      setMessage('선이 서로 꼬였어요. 점을 끌어서 풀어 주세요.');
      return;
    }
    const poly = clockwise(points);
    if (editing.target === 'boundary') setPlan({ ...plan, boundary: poly });
    else {
      const name = editing.name.trim() || `구역 ${plan.zones.length + 1}`;
      if (plan.zones.some((z) => z.name === name && z.id !== editing.id)) {
        setMessage(`같은 이름(${name})의 동이 이미 있어요.`);
        return;
      }
      const zones: Zone[] = editing.id
        ? plan.zones.map((z) => (z.id === editing.id ? { ...z, name, polygon: poly } : z))
        : [...plan.zones, { id: `z${Date.now().toString(36)}`, name, polygon: poly }];
      setPlan({ ...plan, zones });
    }
    setEditing(null);
    setPoints([]);
    setMessage(null);
  };
  const cancel = () => {
    setEditing(null);
    setPoints([]);
    setMessage(null);
  };

  const exportJson = () => {
    const body = {
      boundary: plan.boundary.length ? plan.boundary : null,
      // 층 정보는 서버 변경 메모 5장 형식(합의 전). 정하지 않은 칸은 보내지 않는다.
      zones: plan.zones.length
        ? plan.zones.map((z) => ({
            name: z.name,
            polygon: z.polygon,
            ...(z.floorsAbove ? { floorsAbove: z.floorsAbove } : {}),
            ...(z.floorsBelow ? { floorsBelow: z.floorsBelow } : {}),
            ...(z.floorHeightM ? { floorHeightM: z.floorHeightM } : {}),
          }))
        : null,
    };
    const url = URL.createObjectURL(new Blob([JSON.stringify(body, null, 2)], { type: 'application/json' }));
    const a = document.createElement('a');
    a.href = url;
    a.download = `site-plan-${site.code || site.id}.json`;
    a.click();
    URL.revokeObjectURL(url);
  };

  return (
    <>
      <PageHead
        title="현장 경계"
        desc="현장 테두리와 동(구역) 경계를 지도에 그립니다. 출근할 때 현장 안인지, 동료가 찾아갈 때 어느 동인지에 씁니다."
        right={
          <>
            <button className="btn-ghost" onClick={exportJson} disabled={!plan.boundary.length && !plan.zones.length}>
              서버 형식으로 내보내기
            </button>
            <button className="btn-ghost" onClick={() => setPlan(saved)} disabled={!dirty || !!editing}>
              되돌리기
            </button>
            <button className="btn" onClick={() => onSave({ ...plan, updatedAt: new Date().toISOString() })} disabled={!dirty || !!editing || problems.some((p) => p.blocking)}>
              저장
            </button>
          </>
        }
      />
      <Note tone="warn">
        {isDemo
          ? '시연 현장이에요. 고쳐도 이 브라우저에만 남고 서버에는 보내지 않아요.'
          : "저장하면 서버에 올라가요. 작업자 앱의 '가는 중' 화면과 실시간 위치 도면이 같은 테두리와 동을 써요."}
      </Note>

      <div className="grid-plan">
        <Card className="map-card">
          {editing && (
            <div className="draw-bar">
              <b>{editing.target === 'boundary' ? '현장 테두리' : editing.name || '새 동'}</b>
              <span>지도를 눌러 꼭짓점을 찍으세요. 찍은 점은 끌어서 옮길 수 있어요. ({points.length}개)</span>
              <button className="btn-ghost" onClick={() => setPoints(points.slice(0, -1))} disabled={!points.length}>
                마지막 점 지우기
              </button>
              <button className="btn-ghost" onClick={cancel}>
                취소
              </button>
              <button className="btn" onClick={finish} disabled={points.length < 3}>
                완료
              </button>
            </div>
          )}
          {message && <Note tone="danger">{message}</Note>}
          <SiteMap
            plan={editing ? { ...plan, boundary: editing.target === 'boundary' ? [] : plan.boundary, zones: plan.zones.filter((z) => editing.target !== 'zone' || z.id !== editing.id) } : plan}
            center={site.center}
            draft={editing ? { points, kind: editing.target } : null}
            selectedZoneId={selected}
            onMapClick={editing ? (p) => setPoints((ps) => [...ps, p]) : undefined}
            onDraftMove={(i, p) => setPoints((ps) => ps.map((x, k) => (k === i ? p : x)))}
            onZoneClick={editing ? undefined : (id) => setSelected(id === selected ? null : id)}
            height={560}
            tiles={isDemo ? false : editing ? true : 'faint'}
          />
          {!isDemo && <p className="map-caption">바탕 지도는 위치를 찾는 참고예요. 공사 전 건물이 그대로 보일 수 있어서, 그릴 때만 진하게 보여요.</p>}
        </Card>

        <div className="plan-side">
          <Card title="현장 테두리" action={plan.boundary.length ? <Badge tone="ok">설정됨</Badge> : <Badge tone="warn">없음</Badge>}>
            {plan.boundary.length ? (
              <p className="muted">
                꼭짓점 {plan.boundary.length}개 · 넓이 {fmtArea(areaM2(plan.boundary))}
              </p>
            ) : (
              <p className="muted">테두리가 없으면 서버는 현장 중심에서 300m 안을 현장으로 봅니다.</p>
            )}
            <button className="btn-ghost full" disabled={!!editing} onClick={() => start({ target: 'boundary' }, plan.boundary)}>
              {plan.boundary.length ? '테두리 고치기' : '테두리 그리기'}
            </button>
          </Card>

          <Card title={`동(구역) ${plan.zones.length}개`} sub="이름은 작업자 앱에서 고르는 구역과 맞춰 주세요. 예: 101동">
            <ul className="zone-edit">
              {plan.zones.map((z) => (
                <li key={z.id} className={z.id === selected ? 'sel' : ''} onClick={() => setSelected(z.id)}>
                  <div>
                    <b>{z.name}</b>
                    <span className="muted">
                      {fmtArea(areaM2(z.polygon))} · {floorsText(z)}
                    </span>
                  </div>
                  <div className="row-actions">
                    <button className="link" disabled={!!editing} onClick={(e) => (e.stopPropagation(), start({ target: 'zone', id: z.id, name: z.name }, z.polygon))}>
                      고치기
                    </button>
                    <button
                      className="link danger"
                      disabled={!!editing}
                      onClick={(e) => {
                        e.stopPropagation();
                        if (confirm(`${z.name} 경계를 지울까요? 저장하기 전에는 되돌릴 수 있어요.`)) setPlan({ ...plan, zones: plan.zones.filter((x) => x.id !== z.id) });
                      }}
                    >
                      지우기
                    </button>
                  </div>
                </li>
              ))}
            </ul>
            {!editing && selectedZone && (
              <div className="floor-fields">
                <div className="floor-fields-title">
                  <b>{selectedZone.name}</b> 층 정보 <span className="muted">동·층 현황판의 칸 수와 층 계산에 씁니다</span>
                </div>
                <label className="field">
                  <span>지상 층 수</span>
                  <input type="number" min={1} max={200} inputMode="numeric" placeholder="예: 15" value={selectedZone.floorsAbove ?? ''} onChange={(e) => setZone(selectedZone.id, { floorsAbove: num(e.target.value, 1, 200) })} />
                </label>
                <label className="field">
                  <span>지하 층 수</span>
                  <input type="number" min={0} max={10} inputMode="numeric" placeholder="0" value={selectedZone.floorsBelow ?? ''} onChange={(e) => setZone(selectedZone.id, { floorsBelow: num(e.target.value, 0, 10) })} />
                </label>
                <label className="field">
                  <span>한 층 높이(m, 선택)</span>
                  <input type="number" min={2} max={10} step={0.1} inputMode="decimal" placeholder="예: 3.2 (비우면 높이만)" value={selectedZone.floorHeightM ?? ''} onChange={(e) => setZone(selectedZone.id, { floorHeightM: num(e.target.value, 2, 10, false) })} />
                </label>
              </div>
            )}
            {editing?.target === 'zone' ? (
              <label className="field">
                <span>동 이름</span>
                <input value={editing.name} maxLength={30} placeholder="예: 104동" onChange={(e) => setEditing({ ...editing, name: e.target.value })} autoFocus />
              </label>
            ) : (
              <button className="btn-ghost full" disabled={!!editing} onClick={() => start({ target: 'zone', id: null, name: '' })}>
                + 동 추가
              </button>
            )}
          </Card>

          {problems.length > 0 && (
            <Card title="확인할 것">
              <ul className="problems">
                {problems.map((p) => (
                  <li key={p.text} className={p.blocking ? 'blocking' : ''}>
                    {p.text}
                  </li>
                ))}
              </ul>
            </Card>
          )}
          <p className="fine">
            {saved.updatedAt ? `마지막 저장 ${hhmm(saved.updatedAt)}` : isDemo ? '시연 기본 경계' : '아직 저장 안 함'} · 작업자 위치 이력은 이 화면에 나오지 않아요.
            {!isDemo && saved.updatedAt && (
              <>
                {' '}
                <button className="link danger" onClick={() => confirm('이 브라우저에 저장한 경계를 지울까요?') && onSave(null)}>
                  저장한 경계 지우기
                </button>
              </>
            )}
          </p>
        </div>
      </div>
    </>
  );
}

function check(plan: SitePlan): { text: string; blocking: boolean }[] {
  const out: { text: string; blocking: boolean }[] = [];
  if (plan.boundary.length && selfIntersects(plan.boundary)) out.push({ text: '현장 테두리 선이 꼬였어요.', blocking: true });
  for (const z of plan.zones) {
    if (selfIntersects(z.polygon)) out.push({ text: `${z.name} 선이 꼬였어요.`, blocking: true });
    if (plan.boundary.length >= 3 && z.polygon.some((p) => !contains(plan.boundary, p))) out.push({ text: `${z.name}이 현장 테두리 밖으로 나가요.`, blocking: false });
  }
  for (let a = 0; a < plan.zones.length; a++)
    for (let b = a + 1; b < plan.zones.length; b++) {
      const A = plan.zones[a], B = plan.zones[b];
      if (A.polygon.some((p) => contains(B.polygon, p)) || B.polygon.some((p) => contains(A.polygon, p)))
        out.push({ text: `${A.name}과 ${B.name}이 겹쳐요. 겹친 곳은 먼저 그린 동으로 셉니다.`, blocking: false });
    }
  return out;
}
