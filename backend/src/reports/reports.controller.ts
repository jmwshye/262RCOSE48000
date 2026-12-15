import {
  Controller,
  ForbiddenException,
  BadRequestException,
  Get,
  Header,
  Param,
  ParseUUIDPipe,
  Query,
  Req,
  Res,
  UseGuards,
} from '@nestjs/common';
import type { Response } from 'express';
import { z } from 'zod';
import { parseInput as parse } from '../records/records.js';
import { AuthGuard, type AuthenticatedRequest } from '../auth/auth.guard.js';
import {
  workPeriod,
  incidentQuery,
  incidentListQuery,
  workQuery,
  monthlyQuery,
  makeCsv,
  makePdf,
  type ReportFile,
} from './report-formats.js';
import { ReportsService } from './reports.service.js';
import { makeHistoryPdf } from './history-report.js';

/** 디지털 근로·안전 이력서. CSV는 두지 않는다(표 여러 개를 한 파일로 풀면 읽기 어렵다). */
const historyQuery = z.strictObject({
  month: z
    .string()
    .regex(/^\d{4}-(0[1-9]|1[0-2])$/)
    .optional(),
  from: z.iso.date().optional(),
  to: z.iso.date().optional(),
  userId: z.uuid().toLowerCase().optional(),
  format: z.enum(['json', 'pdf']).default('json'),
});
async function respondHistory(
  res: Response,
  format: 'json' | 'pdf',
  result: Awaited<ReturnType<ReportsService['history']>>,
) {
  res.setHeader('Cache-Control', 'private, no-store');
  if (format === 'json') {
    res.json(result.data);
    return;
  }
  res
    .type('application/pdf')
    .attachment(
      'safeloop-history-' + result.doc.period.from.slice(0, 7) + '.pdf',
    )
    .send(await makeHistoryPdf(result.doc));
}

async function respond(
  res: Response,
  format: 'json' | 'csv' | 'pdf',
  name: string,
  result: { data: unknown; file: ReportFile },
) {
  res.setHeader('Cache-Control', 'private, no-store');
  if (format === 'json') {
    res.json(result.data);
    return;
  }
  const bytes =
    format === 'pdf' ? await makePdf(result.file) : makeCsv(result.file);
  res
    .type(format === 'pdf' ? 'application/pdf' : 'text/csv; charset=utf-8')
    .attachment('safeloop-' + name + '.' + format)
    .send(bytes);
}

@Controller()
@UseGuards(AuthGuard)
export class ReportsController {
  constructor(private readonly service: ReportsService) {}

  @Get('reports/work')
  async myWork(
    @Req() r: AuthenticatedRequest,
    @Query() input: unknown,
    @Res() res: Response,
  ) {
    const q = parse(workQuery, input);
    const report = await this.service.work(
      r.user.id,
      workPeriod(q),
      undefined,
      q.userId,
      q.scope,
    );
    await respond(res, q.format, 'work', report);
  }
  @Get('sites/:siteId/reports/work')
  async worker(
    @Req() r: AuthenticatedRequest,
    @Param('siteId', ParseUUIDPipe) siteId: string,
    @Query() input: unknown,
    @Res() res: Response,
  ) {
    const q = parse(workQuery, input);
    const report = await this.service.work(
      r.user.id,
      workPeriod(q),
      siteId,
      q.userId,
      q.scope,
    );
    await respond(res, q.format, 'work', report);
  }
  @Get('reports/history')
  async myHistory(
    @Req() r: AuthenticatedRequest,
    @Query() input: unknown,
    @Res() res: Response,
  ) {
    const q = parse(historyQuery, input);
    if (q.userId && q.userId !== r.user.id) throw new ForbiddenException();
    await respondHistory(
      res,
      q.format,
      await this.service.history(r.user.id, historyPeriod(q)),
    );
  }
  @Get('sites/:siteId/reports/history')
  async workerHistory(
    @Req() r: AuthenticatedRequest,
    @Param('siteId', ParseUUIDPipe) siteId: string,
    @Query() input: unknown,
    @Res() res: Response,
  ) {
    const q = parse(historyQuery, input);
    await respondHistory(
      res,
      q.format,
      await this.service.history(r.user.id, historyPeriod(q), siteId, q.userId),
    );
  }
  @Get('sites/:siteId/reports/monthly')
  async monthly(
    @Req() r: AuthenticatedRequest,
    @Param('siteId', ParseUUIDPipe) siteId: string,
    @Query() input: unknown,
    @Res() res: Response,
  ) {
    const q = parse(monthlyQuery, input);
    const report = await this.service.monthly(r.user.id, siteId, workPeriod(q));
    await respond(res, q.format, 'monthly', report);
  }
  @Get('sites/:siteId/reports/incidents')
  @Header('Cache-Control', 'private, no-store')
  listIncidents(
    @Req() r: AuthenticatedRequest,
    @Param('siteId', ParseUUIDPipe) siteId: string,
    @Query() input: unknown,
  ) {
    const q = parse(incidentListQuery, input);
    return this.service.incidentList(
      r.user.id,
      siteId,
      workPeriod(q),
      q.limit,
      q.offset,
    );
  }
  @Get('sites/:siteId/reports/incidents/:id')
  async incident(
    @Req() r: AuthenticatedRequest,
    @Param('siteId', ParseUUIDPipe) siteId: string,
    @Param('id', ParseUUIDPipe) id: string,
    @Query() input: unknown,
    @Res() res: Response,
  ) {
    const q = parse(incidentQuery, input);
    const report = await this.service.incident(
      r.user.id,
      siteId,
      id,
      q.format === 'pdf',
    );
    await respond(res, q.format, 'incident', report);
  }
}

// 기간은 한 달(month) 또는 from~to(최대 1년). 근로 기록 보고서와 같은 규칙.
function historyPeriod(q: { month?: string; from?: string; to?: string }) {
  if (q.from || q.to) {
    if (
      !q.from ||
      !q.to ||
      q.month ||
      q.from > q.to ||
      Date.parse(q.to) - Date.parse(q.from) > 365 * 86400000
    )
      throw new BadRequestException('기간을 확인해 주세요.');
  }
  return workPeriod(q);
}
