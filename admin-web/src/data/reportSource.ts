// 보고서 읽기·내려받기. 시연 데이터면 이 브라우저에서 만들고, 서버면 서버 보고서를 그대로 쓴다.
import { DISCLAIMER, saveBlob, workCsv, type IncidentListItem, type IncidentReport, type MonthlyReport, type WorkShift } from '../reports';
import { demoIncidents, demoMonthly } from './demoReports';
import { ApiError, call } from './live';
import type { Source } from './store';

// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Any = any;

export async function loadMonthly(source: Source, month: string): Promise<MonthlyReport> {
  if (source.kind === 'demo') return demoMonthly(month);
  const s = `/sites/${source.siteId}/reports`;
  const o = { token: source.token };
  const [m, w] = await Promise.all([call<Any>(source.baseUrl, `${s}/monthly?month=${month}`, o), call<Any>(source.baseUrl, `${s}/work?month=${month}&scope=all`, o)]);
  return {
    month,
    disclaimer: m.disclaimer ?? DISCLAIMER,
    summary: m.summary,
    workers: m.workers ?? [],
    shifts: (w.shifts ?? []).map(
      (x: Any): WorkShift => ({
        id: x.id, userId: x.userId, name: x.name, workDate: x.workDate, checkedInAt: x.checkedInAt, checkedOutAt: x.checkedOutAt ?? null,
        occupation: x.occupation ?? '', zone: x.zone ?? '', expectedWage: x.expectedWage ?? null, locationStatus: x.locationStatus ?? null,
        safetyCheckAt: x.safetyCheckAt ?? null, workedMinutes: x.workedMinutes ?? null, mutuallyChecked: !!x.mutuallyChecked, photoConfirmed: !!x.photoConfirmed,
      }),
    ),
    dataGaps: m.dataGaps ?? [],
  };
}

export async function loadIncidentList(source: Source, month: string): Promise<IncidentListItem[]> {
  if (source.kind === 'demo') return demoIncidents(month).list;
  const r = await call<Any>(source.baseUrl, `/sites/${source.siteId}/reports/incidents?month=${month}&limit=100`, { token: source.token });
  return (r.incidents ?? []).map((i: Any) => ({ id: i.id, workerName: i.workerName, zone: i.zone ?? null, source: i.source, status: i.status, createdAt: i.createdAt, closedAt: i.closedAt ?? null }));
}

export async function loadIncidentReport(source: Source, id: string, month: string): Promise<IncidentReport> {
  if (source.kind === 'demo') {
    const r = demoIncidents(month).reports.get(id);
    if (!r) throw new Error('보고서를 찾지 못했어요.');
    return r;
  }
  const r = await call<Any>(source.baseUrl, `/sites/${source.siteId}/reports/incidents/${id}`, { token: source.token });
  const x = r.incident;
  const ppe = x.ppeEvidence;
  return {
    id: x.id, generatedAt: r.generatedAt, workerName: x.worker?.name ?? '', siteName: x.siteName ?? '', occupation: x.occupation ?? null, zone: x.zone ?? null,
    workDate: x.workDate, source: x.source, status: x.status, createdAt: x.createdAt, peakG: x.peakG ?? null, workerResponse: x.workerResponse ?? null,
    workerRespondedAt: x.workerRespondedAt ?? null, escalatedAt: x.escalatedAt ?? null, acceptedAt: x.acceptedAt ?? null, arrivedAt: x.arrivedAt ?? null,
    observation: x.observation ?? null, observedAt: x.observedAt ?? null, closedAt: x.closedAt ?? null, resolution: x.resolution ?? null,
    recipients: x.recipients ?? [], dialerOpenedAt: x.dialerOpenedAt ?? [], hasScenePhoto: !!x.scenePhotoId,
    ppe: ppe
      ? {
          status: ppe.status,
          completedAt: ppe.completedAt ?? null,
          checks: (ppe.checks ?? []).map((c: Any) => ({ photographer: c.photographer?.name ?? '', subject: c.subject?.name ?? '', at: c.serverReceivedAt, outcome: c.outcome, evidence: c.evidence })),
        }
      : null,
    eventCount: (r.events ?? []).length,
    dataGaps: r.dataGaps ?? [],
    disclaimer: r.disclaimer ?? DISCLAIMER,
  };
}

export type DownloadKind =
  | { kind: 'work'; month: string }
  | { kind: 'monthly'; month: string }
  | { kind: 'incident'; id: string }
  // 12/14 디지털 근로·안전 이력서. 이 현장의 그 작업자 기록만 서버가 PDF로 만든다(앱과 같은 문서).
  | { kind: 'history'; month: string; userId: string };

/** 시연 데이터는 CSV만 이 브라우저에서 만든다. PDF는 서버가 만든다. */
export function canDownload(source: Source, d: DownloadKind, format: 'csv' | 'pdf') {
  if (source.kind === 'live') return !((d.kind === 'incident' || d.kind === 'history') && format === 'csv');
  return d.kind === 'work' && format === 'csv';
}

export async function download(source: Source, d: DownloadKind, format: 'csv' | 'pdf', monthly?: MonthlyReport) {
  if (source.kind === 'demo') {
    if (d.kind === 'work' && format === 'csv' && monthly) saveBlob(new Blob([workCsv(monthly)], { type: 'text/csv;charset=utf-8' }), `safeloop-work-${d.month}-demo.csv`);
    return;
  }
  const s = `/sites/${source.siteId}/reports`;
  const path = d.kind === 'history' ? `${s}/history?month=${d.month}&userId=${d.userId}&format=pdf` : d.kind === 'work' ? `${s}/work?month=${d.month}&scope=all&format=${format}` : d.kind === 'monthly' ? `${s}/monthly?month=${d.month}&format=${format}` : `${s}/incidents/${d.id}?format=${format}`;
  const res = await fetch(source.baseUrl.replace(/\/$/, '') + path, { headers: { Authorization: `Bearer ${source.token}` } });
  if (!res.ok) {
    const body = await res.json().catch(() => ({}));
    throw new ApiError(res.status, body?.error?.code ?? '', body?.error?.message ?? `내려받기 실패 (${res.status})`);
  }
  const cd = res.headers.get('content-disposition') ?? '';
  const name = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(cd)?.[1] ?? `safeloop-${d.kind}.${format}`;
  saveBlob(await res.blob(), decodeURIComponent(name));
}
