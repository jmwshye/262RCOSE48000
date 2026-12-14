import { fileURLToPath } from 'node:url';
import PDFDocument from 'pdfkit';
import { displayG, displayTime, displayValue } from './report-formats.js';

/**
 * 디지털 근로·안전 이력서(12/14).
 * 작업자 한 사람의 출퇴근, 작업 전 확인, 사고·긴급 대응 기록을 한 문서로 묶는다.
 * 앱(본인)과 관리자 웹(그 현장의 반장)이 같은 서버 문서를 받는다.
 * 익명 위험 신고는 신고자를 드러낼 수 있어 넣지 않는다. 예상 일당은 실제 지급액이 아니라서 넣지 않는다.
 */
export type HistoryShift = {
  id: string;
  workDate: string;
  siteName: string | null;
  occupation: string | null;
  zone: string | null;
  checkedInAt: Date | string;
  checkedOutAt: Date | string | null;
  workedMinutes: number | null;
  locationStatus: string | null;
  safetyCheckAt: Date | string | null;
  mutuallyChecked: boolean;
  photoConfirmed: boolean;
};
export type HistoryIncident = {
  id: string;
  siteName: string | null;
  zone: string | null;
  source: string;
  status: string;
  createdAt: Date | string;
  peakG: number | null;
  workerResponse: string | null;
  workerRespondedAt: Date | string | null;
  escalatedAt: Date | string | null;
  acceptedAt: Date | string | null;
  arrivedAt: Date | string | null;
  observation: string | null;
  observedAt: Date | string | null;
  resolution: string | null;
  closedAt: Date | string | null;
};
export type HistoryCorrection = {
  id: string;
  eventId: string;
  status: string;
  note: string | null;
  reviewNote: string | null;
  createdAt: Date | string;
  reviewedAt: Date | string | null;
};
export type HistoryDoc = {
  documentId: string;
  fingerprint: string;
  generatedAt: Date;
  period: { from: string; to: string };
  workerName: string;
  /** 관리자 웹에서 만든 문서는 그 현장 기록만 담는다. */
  siteScope: string | null;
  shifts: HistoryShift[];
  incidents: HistoryIncident[];
  events: { total: number; human: number; system: number };
  corrections: HistoryCorrection[];
  gaps: string[];
};

/**
 * 이 문서를 어디에 쓸 수 있는지와 그 근거(2026-12-14 확인).
 * 앱·관리자 웹이 같은 목록을 보이도록 JSON에도 그대로 싣는다.
 */
export const historyUses = [
  {
    use: '산재 요양급여 신청',
    where: '3장 사고·긴급 대응, 1장의 그날 출근',
    basis:
      '산업재해보상보험법 제41조(요양급여의 신청). 2018년부터 신청서에 사업주 확인이 없어도 근로자가 직접 신청하고, 공단이 사업주에게 재해 경위를 확인합니다. 신청서의 재해 발생 경위를 쓸 때 시각과 순서를 맞춰 보는 자료로 씁니다.',
  },
  {
    use: '산업재해조사표와 대조',
    where: '3장 사고·긴급 대응',
    basis:
      '산업안전보건법 제57조, 같은 법 시행규칙 제73조. 사망 또는 3일 이상 휴업 재해는 사업주가 1개월 안에 산업재해조사표를 내고 근로자대표의 확인을 받습니다. 조사표의 발생 일시·경위와 이 기록을 맞춰 봅니다.',
  },
  {
    use: '고용보험 일용근로 내역 대조',
    where: '1장 근로 이력',
    basis:
      '고용보험법 제15조(사업주는 일용근로자의 근로내용을 다음 달 15일까지 신고), 제17조(근로자는 언제든지 피보험자격 확인을 청구). 고용보험 누리집의 근로 내역과 날짜별로 대조합니다.',
  },
  {
    use: '건설근로자 퇴직공제 근로일수 대조',
    where: '1장 근로 이력',
    basis:
      '「건설근로자의 고용개선 등에 관한 법률」의 퇴직공제. 사업주가 근로일수를 건설근로자공제회에 신고합니다. 공제회 적립내역(앱·현장 관리사무소 출력)과 날짜별로 대조합니다.',
  },
  {
    use: '임금명세서의 근로일수·근로시간 대조',
    where: '1장 근로 이력',
    basis:
      '근로기준법 제48조 제2항. 임금명세서에는 근로일수와 총 근로시간 등이 적힙니다. 이 문서의 근무 시간은 출퇴근 버튼을 누른 시각으로 잰 값입니다.',
  },
  {
    use: '내 기록을 받을 권리',
    where: '문서 전체',
    basis:
      '개인정보 보호법 제35조(열람), 제35조의2(전송 요구). 앱에 남은 본인 기록을 본인이 받아 볼 수 있습니다.',
  },
  {
    use: '전자 기록의 효력과 바뀌지 않았는지 확인',
    where: '4장 기록 무결성',
    basis:
      '전자문서 및 전자거래 기본법 제4조. 전자 형태라는 이유만으로 효력이 부인되지 않습니다. 원본 기록은 고치지 않고 정정 기록을 덧붙이며, 각 원본 기록의 해시와 이 문서의 지문으로 바뀌지 않았는지 확인합니다.',
  },
] as const;

export const historyNotice =
  '앱에 남은 기록을 정리한 참고 자료입니다. 공적 증명서가 아니며, 제출 자료로 받아들일지는 각 기관이 판단합니다. 사고 원인이나 법률상 책임을 판단하지 않습니다.';
export const historyLawCheck =
  '법령은 2026년 12월 기준으로 정리했습니다. 제출 전에 국가법령정보센터(law.go.kr), 근로복지공단(1588-0075), 건설근로자공제회에서 현행 기준을 확인하세요.';

const C = {
  ink: '#14181C',
  muted: '#4A535C',
  brand: '#1B4F9C',
  ok: '#12764A',
  amber: '#5C3B00',
  line: '#CDCEC8',
  head: '#EEEDE8',
  band: '#FFC20E',
};
const fontPath = fileURLToPath(
  new URL('../../assets/fonts/NotoSansKR.ttf', import.meta.url),
);

function hm(value: Date | string | null | undefined) {
  return displayTime(value)?.slice(11, 16) ?? '';
}
function minutesText(m: number | null) {
  if (m === null) return '퇴근 미기록';
  return `${Math.floor(m / 60)}시간 ${m % 60}분`;
}
export function historyTotals(doc: HistoryDoc) {
  const done = doc.shifts.filter((s) => s.workedMinutes !== null);
  return {
    workDays: doc.shifts.length,
    sites: new Set(doc.shifts.map((s) => s.siteName ?? '현장 미연결')).size,
    workedMinutes: done.reduce((n, s) => n + (s.workedMinutes ?? 0), 0),
    openShifts: doc.shifts.length - done.length,
    selfChecks: doc.shifts.filter((s) => s.safetyCheckAt !== null).length,
    mutualChecks: doc.shifts.filter((s) => s.mutuallyChecked).length,
    photoChecks: doc.shifts.filter((s) => s.photoConfirmed).length,
    incidents: doc.incidents.length,
  };
}

type Evidence = '사람 확인' | '시스템 추정' | '시스템 기록';
type TimelineRow = { at: Date | string; what: string; evidence: Evidence };
/** 사고 한 건의 흐름. 센서 결과는 시스템 추정, 사람이 누르거나 본 것은 사람 확인으로 나눈다(제품 규칙). */
export function incidentTimeline(i: HistoryIncident): TimelineRow[] {
  const rows: (TimelineRow | null)[] = [
    {
      at: i.createdAt,
      what:
        i.source === 'abnormal_movement'
          ? `이상 움직임 감지${i.peakG === null ? '' : ` (최대 충격 ${displayG(i.peakG)}G)`}`
          : '본인이 직접 도움 요청',
      evidence: i.source === 'abnormal_movement' ? '시스템 추정' : '사람 확인',
    },
    i.workerRespondedAt
      ? {
          at: i.workerRespondedAt,
          what: `본인 응답: ${displayValue(i.workerResponse) ?? '응답'}`,
          evidence: '사람 확인',
        }
      : null,
    i.escalatedAt
      ? {
          at: i.escalatedAt,
          what: '안전 동료·반장 호출',
          evidence: '시스템 기록',
        }
      : null,
    i.acceptedAt
      ? {
          at: i.acceptedAt,
          what: '동료가 현장 확인 수락',
          evidence: '사람 확인',
        }
      : null,
    i.arrivedAt
      ? { at: i.arrivedAt, what: '동료 현장 도착', evidence: '사람 확인' }
      : null,
    i.observedAt
      ? {
          at: i.observedAt,
          what: `현장 상태: ${displayValue(i.observation) ?? '확인'}`,
          evidence: '사람 확인',
        }
      : null,
    i.closedAt
      ? {
          at: i.closedAt,
          what: `대응 종료: ${displayValue(i.resolution) ?? '종료'}`,
          evidence: '사람 확인',
        }
      : null,
  ];
  return rows.filter((r): r is TimelineRow => r !== null);
}

type Col = { label: string; width: number; align?: 'left' | 'right' };

/** pdfkit 위에 표지판처럼 단정한 표를 그린다. 쪽이 넘어가면 머리줄을 다시 그린다. */
function drawTable(pdf: PDFKit.PDFDocument, cols: Col[], rows: string[][]) {
  const left = pdf.page.margins.left;
  const pad = 5;
  const size = 8.6;
  const header = () => {
    const h = 20;
    if (pdf.y + h > bottom(pdf)) pdf.addPage();
    const y = pdf.y;
    pdf.rect(left, y, sum(cols), h).fill(C.head);
    let x = left;
    pdf.fillColor(C.muted).fontSize(8);
    for (const c of cols) {
      pdf.text(c.label, x + pad, y + 6, {
        width: c.width - pad * 2,
        align: c.align ?? 'left',
        lineBreak: false,
      });
      x += c.width;
    }
    pdf.y = y + h;
  };
  header();
  for (const row of rows) {
    pdf.fontSize(size);
    const h =
      Math.max(
        ...row.map((cell, i) =>
          pdf.heightOfString(cell || '-', { width: cols[i].width - pad * 2 }),
        ),
      ) +
      pad * 2;
    if (pdf.y + h > bottom(pdf)) {
      pdf.addPage();
      header();
    }
    const y = pdf.y;
    let x = left;
    row.forEach((cell, i) => {
      const c = cols[i];
      const tag = cell === '사람 확인' || cell === '시스템 추정';
      if (tag) {
        const w = pdf.widthOfString(cell) + 8;
        const box = pdf.rect(x + pad - 2, y + pad - 2, w, 14);
        if (cell === '시스템 추정') box.dash(2, { space: 2 }).stroke(C.amber);
        else box.stroke(C.ok);
        pdf.undash();
      }
      pdf
        .fillColor(
          cell === '시스템 추정'
            ? C.amber
            : cell === '사람 확인'
              ? C.ok
              : cell === '퇴근 미기록' || cell === '없음'
                ? C.amber
                : C.ink,
        )
        .text(cell || '-', x + pad + (tag ? 2 : 0), y + pad, {
          width: c.width - pad * 2,
          align: c.align ?? 'left',
        });
      x += c.width;
    });
    pdf
      .moveTo(left, y + h)
      .lineTo(left + sum(cols), y + h)
      .lineWidth(0.6)
      .stroke(C.line);
    pdf.y = y + h;
  }
  pdf.x = left;
}
const sum = (cols: Col[]) => cols.reduce((n, c) => n + c.width, 0);
const bottom = (pdf: PDFKit.PDFDocument) =>
  pdf.page.height - pdf.page.margins.bottom;

function heading(
  pdf: PDFKit.PDFDocument,
  number: string,
  title: string,
  lead?: string,
) {
  if (pdf.y > bottom(pdf) - 90) pdf.addPage();
  pdf.moveDown(1.1);
  const left = pdf.page.margins.left;
  const y = pdf.y;
  pdf.rect(left, y + 2, 4, 14).fill(C.ink);
  pdf
    .fillColor(C.ink)
    .fontSize(13)
    .text(`${number}  ${title}`, left + 12, y, { lineBreak: false });
  pdf.y = y + 20;
  pdf.x = left;
  if (lead)
    pdf
      .fillColor(C.muted)
      .fontSize(8.8)
      .text(lead, { lineGap: 2 })
      .moveDown(0.4);
}

function keyValues(
  pdf: PDFKit.PDFDocument,
  pairs: [string, string][],
  width: number,
) {
  const left = pdf.page.margins.left;
  const key = 112;
  for (const [k, v] of pairs) {
    pdf.fontSize(9.4);
    const h = pdf.heightOfString(v, { width: width - key - 10 }) + 10;
    const y = pdf.y;
    pdf
      .fillColor(C.muted)
      .text(k, left, y + 5, { width: key, lineBreak: false });
    pdf
      .fillColor(C.ink)
      .text(v, left + key, y + 5, { width: width - key - 10 });
    pdf
      .moveTo(left, y + h)
      .lineTo(left + width, y + h)
      .lineWidth(0.6)
      .stroke(C.line);
    pdf.y = y + h;
  }
  pdf.x = left;
}

export function makeHistoryPdf(doc: HistoryDoc): Promise<Buffer> {
  return new Promise((resolve, reject) => {
    const pdf = new PDFDocument({
      size: 'A4',
      margins: { top: 48, bottom: 56, left: 48, right: 48 },
      bufferPages: true,
      info: {
        Title: `디지털 근로·안전 이력서 ${doc.workerName}`,
        Author: 'SafeLoop',
        Subject: `${doc.period.from} ~ ${doc.period.to}`,
      },
    });
    const chunks: Buffer[] = [];
    pdf.on('data', (chunk: Buffer) => chunks.push(chunk));
    pdf.on('error', reject);
    pdf.on('end', () => resolve(Buffer.concat(chunks)));
    pdf.font(fontPath);
    const width = pdf.page.width - 96;
    const left = 48;
    const t = historyTotals(doc);

    // 머리: 노랑 띠 한 줄(현장 표지판), 제목, 누가·언제
    pdf.rect(0, 0, pdf.page.width, 8).fill(C.band);
    pdf.fillColor(C.ink).fontSize(21).text('디지털 근로·안전 이력서', left, 40);
    pdf
      .fillColor(C.muted)
      .fontSize(9.4)
      .text(
        `${doc.workerName} · ${doc.period.from} ~ ${doc.period.to}${doc.siteScope ? ` · ${doc.siteScope} 기록만` : ' · 모든 현장'}`,
      );
    pdf.moveDown(0.8);
    pdf.rect(left, pdf.y, width, 0.8).fill(C.ink);
    pdf.moveDown(0.6);

    keyValues(
      pdf,
      [
        ['작업자', doc.workerName],
        ['기간', `${doc.period.from} ~ ${doc.period.to}`],
        ['근로일', `${t.workDays}일 · 현장 ${t.sites}곳`],
        [
          '근무 시간 합계',
          `${minutesText(t.workedMinutes)}${t.openShifts ? ` (퇴근 미기록 ${t.openShifts}일은 합계에서 뺌)` : ''}`,
        ],
        ['작업 전 확인', `${t.selfChecks}일 / ${t.workDays}일`],
        [
          '동료 교차 확인',
          `${t.mutualChecks}일 (사진 ${t.photoChecks}일, 사진 없이 진술 ${t.mutualChecks - t.photoChecks}일)`,
        ],
        ['사고·긴급 대응', t.incidents ? `${t.incidents}건 (3장)` : '없음'],
        ['문서 번호', doc.documentId],
        ['생성 시각', `${displayTime(doc.generatedAt)} (한국 시간)`],
      ],
      width,
    );
    pdf.moveDown(0.6);
    pdf.fillColor(C.muted).fontSize(8.4).text(historyNotice, { lineGap: 2 });

    heading(
      pdf,
      '1',
      '근로 이력',
      '출근·퇴근 버튼을 누른 시각입니다. 고용보험 일용근로 내역, 퇴직공제 적립내역, 임금명세서와 날짜별로 대조할 수 있습니다.',
    );
    drawTable(
      pdf,
      [
        { label: '날짜', width: 66 },
        { label: '현장', width: 110 },
        { label: '직종 · 구역', width: 104 },
        { label: '출근', width: 44 },
        { label: '퇴근', width: 44 },
        { label: '근무 시간', width: 70, align: 'right' },
        { label: '출근 위치', width: width - 438 },
      ],
      doc.shifts.map((s) => [
        s.workDate,
        s.siteName ?? '현장 미연결',
        [s.occupation, s.zone].filter(Boolean).join(' · '),
        hm(s.checkedInAt),
        hm(s.checkedOutAt) || '-',
        minutesText(s.workedMinutes),
        s.locationStatus === 'inside'
          ? '현장 안'
          : s.locationStatus === 'outside'
            ? '현장 밖'
            : '확인 안 됨',
      ]),
    );
    if (!doc.shifts.length)
      pdf
        .fillColor(C.muted)
        .fontSize(9)
        .text('이 기간에 출근 기록이 없습니다.');

    heading(
      pdf,
      '2',
      '안전 이력',
      '작업 전 3가지 확인과 안전 동료와의 교차 확인입니다. 점검을 하지 않아도 근로 기록은 그대로 남습니다.',
    );
    drawTable(
      pdf,
      [
        { label: '날짜', width: 66 },
        { label: '현장', width: 130 },
        { label: '작업 전 3가지 확인', width: 120 },
        { label: '동료 교차 확인', width: width - 316 },
      ],
      doc.shifts.map((s) => [
        s.workDate,
        s.siteName ?? '현장 미연결',
        s.safetyCheckAt ? `확인 ${hm(s.safetyCheckAt)}` : '없음',
        s.mutuallyChecked
          ? s.photoConfirmed
            ? '서로 확인 · 사진'
            : '서로 확인 · 사진 없이 진술'
          : '없음',
      ]),
    );

    heading(
      pdf,
      '3',
      '사고·긴급 대응 기록',
      '센서가 만든 신호는 시스템 추정(점선), 사람이 누르거나 직접 본 것은 사람 확인(실선)으로 나눴습니다. 119 버튼은 전화 화면만 열며 신고 접수 기록이 아닙니다.',
    );
    if (!doc.incidents.length)
      pdf
        .fillColor(C.muted)
        .fontSize(9)
        .text('이 기간에 사고·긴급 대응 기록이 없습니다.');
    doc.incidents.forEach((i, n) => {
      if (pdf.y > bottom(pdf) - 120) pdf.addPage();
      pdf.moveDown(0.5);
      pdf
        .fillColor(C.ink)
        .fontSize(10.4)
        .text(
          `사건 ${n + 1} · ${displayTime(i.createdAt)?.slice(0, 16)} · ${[i.siteName, i.zone].filter(Boolean).join(' ')}`,
        );
      pdf.fillColor(C.muted).fontSize(8).text(`사건 ID ${i.id}`).moveDown(0.3);
      drawTable(
        pdf,
        [
          { label: '시각', width: 60 },
          { label: '무슨 일', width: width - 150 },
          { label: '근거', width: 90 },
        ],
        incidentTimeline(i).map((r) => [hm(r.at), r.what, r.evidence]),
      );
    });

    heading(
      pdf,
      '4',
      '기록 무결성',
      '원본 기록은 고치지 않고, 잘못된 것은 정정 기록을 덧붙입니다. 같은 기록으로 다시 만들면 같은 지문이 나옵니다.',
    );
    keyValues(
      pdf,
      [
        [
          '원본 기록',
          `${doc.events.total}건 (사람 확인 ${doc.events.human}건, 시스템 기록·추정 ${doc.events.system}건)`,
        ],
        [
          '정정 요청',
          doc.corrections.length
            ? `${doc.corrections.length}건 (아래 표)`
            : '없음',
        ],
        ['문서 지문(SHA-256)', doc.fingerprint],
        [
          '빠진 기록',
          doc.gaps.length ? doc.gaps.join(' / ') : '확인된 누락 없음',
        ],
      ],
      width,
    );
    if (doc.corrections.length) {
      pdf.moveDown(0.6);
      drawTable(
        pdf,
        [
          { label: '요청 시각', width: 92 },
          { label: '요청 내용', width: width - 274 },
          { label: '처리', width: 60 },
          { label: '검토 내용', width: 122 },
        ],
        doc.corrections.map((c) => [
          displayTime(c.createdAt)?.slice(0, 16) ?? '',
          c.note ?? '',
          displayValue(c.status) ?? c.status,
          c.reviewNote ?? '',
        ]),
      );
    }

    heading(pdf, '5', '이 문서를 쓰는 곳과 근거');
    drawTable(
      pdf,
      [
        { label: '쓰는 곳', width: 104 },
        { label: '볼 곳', width: 96 },
        { label: '근거와 확인할 점', width: width - 200 },
      ],
      historyUses.map((u) => [u.use, u.where, u.basis]),
    );
    pdf.moveDown(0.6);
    pdf.fillColor(C.muted).fontSize(8.4).text(historyLawCheck, { lineGap: 2 });

    // 쪽마다 아래에 문서 번호와 쪽수. 아래 여백 안에 쓰므로 잠깐 여백을 0으로 둔다.
    const range = pdf.bufferedPageRange();
    for (let p = range.start; p < range.start + range.count; p++) {
      pdf.switchToPage(p);
      const keep = pdf.page.margins.bottom;
      pdf.page.margins.bottom = 0;
      pdf
        .fillColor(C.muted)
        .fontSize(7.6)
        .text(
          `안전고리 디지털 근로·안전 이력서 · ${doc.workerName} · 문서 번호 ${doc.documentId} · ${p - range.start + 1} / ${range.count}`,
          left,
          pdf.page.height - 34,
          { width, align: 'center', lineBreak: false },
        );
      pdf.page.margins.bottom = keep;
    }
    pdf.end();
  });
}
