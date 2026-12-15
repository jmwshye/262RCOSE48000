import {
  BadRequestException,
  ConflictException,
  Injectable,
  Logger,
  NotFoundException,
} from '@nestjs/common';
import { and, desc, eq, gt, gte, isNull, lt, lte, sql } from 'drizzle-orm';
import { DatabaseService } from '../database.service.js';
import { attendances, sites } from '../database/schema.js';
import { incidentRecipients, incidents } from '../database/incident-schema.js';
import {
  barometerCalibrations as calibrations,
  heightEstimates,
  incidentPressures,
  siteWeatherStations,
  type WeatherStation,
} from '../database/weather-schema.js';
import { requireSiteMember } from '../sites/site-access.js';
import { estimateHeight, phoneReadingProblem } from './height.js';
import { KmaClient } from './kma.client.js';
import {
  type MinuteReading,
  nearestStations,
  qualityFilter,
  trendHpaPerMin,
} from './kma-format.js';
import type {
  CalibrationBody,
  IncidentPressureBody,
} from './weather.schemas.js';

const MIN = 60_000;
const DAY = 24 * 3600_000;
/** 기상청 값이 이보다 오래되면 기준으로 쓰지 않는다 */
const STALE_MS = 20 * MIN;
/** 같은 사건에 이 안에서 같은 값으로 다시 온 기압은 같은 충격을 다시 보낸 것으로 보고 처음 값을 둔다.
 * 값이 다르면 2분 안이어도 다시 넘어진 새 충격이다(폰은 다시 보낼 때 저장해 둔 같은 몸체를 보낸다). */
const RESEND_MS = 2 * MIN;

type Calibration = typeof calibrations.$inferSelect;
type Estimate = typeof heightEstimates.$inferSelect;

/**
 * 기상청 기압 기준 높이 추정(시험 중). 서버 스위치 KMA_PRESSURE_ENABLED=true와 KMA_AUTH_KEY가 있어야 기상청을 부른다.
 * 호출 흐름과는 따로 돈다. 여기서 실패해도 출근·호출은 그대로다. 결과는 항상 시스템 추정이다.
 */
@Injectable()
export class WeatherService {
  private readonly logger = new Logger(WeatherService.name);
  readonly client: KmaClient | null;

  constructor(private readonly database: DatabaseService) {
    const key = process.env.KMA_AUTH_KEY?.trim();
    this.client =
      process.env.KMA_PRESSURE_ENABLED === 'true' && key
        ? new KmaClient(key, process.env.KMA_BASE_URL?.trim() || undefined)
        : null;
  }

  private get db() {
    return this.database.db;
  }

  /**
   * 현장에서 가까운 기압 관측소(최대 3곳). 처음 한 번 고르고 저장한다. 현장 중심 좌표가 없거나 기상청을 못 부르면 빈 목록이고,
   * 저장하지 않아 다음에 다시 고른다. 기압을 실제로 재는지는 최근 20분 매분자료에 PA가 있는지로 확인한다.
   */
  async stationsFor(siteId: string): Promise<WeatherStation[]> {
    const [saved] = await this.db
      .select()
      .from(siteWeatherStations)
      .where(eq(siteWeatherStations.siteId, siteId));
    if (saved?.stations.length) return saved.stations;
    if (!this.client) return [];
    const [site] = await this.db
      .select({ latitude: sites.latitude, longitude: sites.longitude })
      .from(sites)
      .where(eq(sites.id, siteId));
    if (site?.latitude == null || site.longitude == null) return [];
    const center = { latitude: site.latitude, longitude: site.longitude };
    const now = Date.now();
    const chosen: WeatherStation[] = [];
    for (const s of nearestStations(center, await this.client.stations(), 8)) {
      if (chosen.length >= 3) break;
      try {
        const rows = qualityFilter(
          await this.client.minutes(s.stn, now - 20 * MIN, now),
        );
        if (!rows.length) continue;
        chosen.push({
          stn: s.stn,
          name: s.name,
          latitude: s.latitude,
          longitude: s.longitude,
          elevationM: s.elevationM,
          distanceKm: Math.round(s.distanceKm * 10) / 10,
        });
      } catch {
        // 이 관측소는 건너뛴다.
      }
    }
    if (chosen.length)
      await this.db
        .insert(siteWeatherStations)
        .values({ siteId, stations: chosen, selectedAt: new Date() })
        .onConflictDoNothing();
    return chosen;
  }

  private async series(stn: number, at: number) {
    if (!this.client) return [];
    return qualityFilter(
      await this.client.minutes(stn, at - 40 * MIN, at + 2 * MIN),
    );
  }

  /** at 시각의 분과 같은 분의 값(앞뒤 1분 안에서 가장 가까운 값) */
  private exact(rows: MinuteReading[], at: number) {
    return rows
      .filter((r) => Math.abs(r.at - at) <= MIN)
      .sort((a, b) => Math.abs(a.at - at) - Math.abs(b.at - at))[0];
  }

  // ---- 출근 보정 ----

  async calibrate(userId: string, attendanceId: string, body: CalibrationBody) {
    const [attendance] = await this.db
      .select()
      .from(attendances)
      .where(
        and(eq(attendances.id, attendanceId), eq(attendances.userId, userId)),
      );
    if (!attendance) throw new NotFoundException();
    if (attendance.checkedOutAt || !attendance.siteId)
      throw new ConflictException();
    const now = Date.now();
    const base = {
      attendanceId,
      userId,
      siteId: attendance.siteId,
      atSite: attendance.locationStatus === 'inside',
      createdAt: new Date(now),
    };
    if (!body.available) {
      const [row] = await this.db
        .insert(calibrations)
        .values({
          ...base,
          available: false,
          capturedAt: new Date(now),
          status: 'no_barometer',
        })
        .returning();
      return { calibration: publicCalibration(row) };
    }
    const at = Date.parse(body.capturedAt);
    if (at > now + 2 * MIN || at < now - DAY) throw new BadRequestException();
    const phone = {
      ...base,
      available: true,
      phoneHpa: body.hpa,
      samples: body.samples,
      spreadHpa: body.spreadHpa,
      capturedAt: new Date(Math.min(at, now)),
    };
    const problem = phoneReadingProblem(body);
    let values: typeof calibrations.$inferInsert;
    if (problem) values = { ...phone, status: 'rejected', reason: problem };
    else if (!this.client)
      values = { ...phone, status: 'no_reference', reason: 'disabled' };
    else values = await this.withReference(phone, attendance.siteId);
    const [row] = await this.db.insert(calibrations).values(values).returning();
    return { calibration: publicCalibration(row) };
  }

  /** 출근한 분의 기상청 값을 붙인다. 아직 발표 전이면 발표 대기로 두고 WeatherWorker가 다시 본다 */
  private async withReference(
    phone: Omit<typeof calibrations.$inferInsert, 'status'>,
    siteId: string,
  ): Promise<typeof calibrations.$inferInsert> {
    let stations: WeatherStation[] = [];
    try {
      stations = await this.stationsFor(siteId);
    } catch {
      this.logger.warn(
        '기상청 관측소를 고르지 못했습니다. 다음에 다시 고릅니다.',
      );
    }
    if (!stations.length) {
      // 현장 좌표가 없으면 기다려도 관측소를 고를 수 없다. 하루 동안 다시 보지 않게 바로 기준 없음으로 둔다.
      const [site] = await this.db
        .select({ latitude: sites.latitude, longitude: sites.longitude })
        .from(sites)
        .where(eq(sites.id, siteId));
      const status =
        site?.latitude == null || site.longitude == null
          ? 'no_reference'
          : 'pending_reference';
      return { ...phone, status, reason: 'no_station' };
    }
    const at = phone.capturedAt!.valueOf();
    for (const station of stations) {
      try {
        const hit = this.exact(await this.series(station.stn, at), at);
        if (!hit) continue;
        return {
          ...phone,
          station,
          referenceHpa: hit.pa,
          referenceAt: new Date(hit.at),
          referenceTa: hit.ta,
          offsetHpa: Math.round((phone.phoneHpa! - hit.pa!) * 1000) / 1000,
          status: 'ok',
          reason: null,
        };
      } catch {
        // 다음 관측소
      }
    }
    return { ...phone, station: stations[0], status: 'pending_reference' };
  }

  // ---- 사고 기압과 높이 ----

  async recordIncidentPressure(
    userId: string,
    incidentId: string,
    body: IncidentPressureBody,
  ) {
    const [incident] = await this.db
      .select({ id: incidents.id })
      .from(incidents)
      .where(and(eq(incidents.id, incidentId), eq(incidents.workerId, userId)));
    if (!incident) throw new NotFoundException();
    const now = Date.now();
    const at = Date.parse(body.capturedAt);
    if (at > now + 2 * MIN || at < now - DAY) throw new BadRequestException();
    const capturedAt = new Date(Math.min(at, now));
    // 같은 충격을 다시 보낸 것이면 처음 값을 둔다. 같은 사건에 온 새 충격이면 줄을 덧붙인다.
    // 미래 시각은 지금으로 당겨 저장해 다시 보낸 시각이 조금 다를 수 있어, 시각은 2분 안이고 값이 같으면 다시 보낸 것으로 본다.
    const [resent] = await this.db
      .select({ at: incidentPressures.capturedAt })
      .from(incidentPressures)
      .where(
        and(
          eq(incidentPressures.incidentId, incidentId),
          eq(incidentPressures.hpa, body.hpa),
          gt(
            incidentPressures.capturedAt,
            new Date(capturedAt.valueOf() - RESEND_MS),
          ),
          lt(
            incidentPressures.capturedAt,
            new Date(capturedAt.valueOf() + RESEND_MS),
          ),
        ),
      )
      .limit(1);
    if (!resent)
      await this.db
        .insert(incidentPressures)
        .values({
          incidentId,
          hpa: body.hpa,
          samples: body.samples,
          spreadHpa: body.spreadHpa,
          capturedAt,
          createdAt: new Date(now),
        })
        .onConflictDoNothing();
    try {
      await this.estimate(incidentId);
    } catch {
      this.logger.warn('높이 추정을 다음 주기로 미룹니다.');
    }
    return this.heightView(incidentId);
  }

  async height(userId: string, incidentId: string) {
    const [incident] = await this.db
      .select({
        workerId: incidents.workerId,
        foremanId: incidents.foremanId,
      })
      .from(incidents)
      .where(eq(incidents.id, incidentId));
    if (!incident) throw new NotFoundException();
    if (incident.workerId !== userId && incident.foremanId !== userId) {
      const [invited] = await this.db
        .select({ id: incidentRecipients.id })
        .from(incidentRecipients)
        .where(
          and(
            eq(incidentRecipients.incidentId, incidentId),
            eq(incidentRecipients.userId, userId),
          ),
        );
      if (!invited) throw new NotFoundException();
    }
    return this.heightView(incidentId);
  }

  private async heightView(incidentId: string) {
    const rows = await this.db
      .select()
      .from(heightEstimates)
      .where(eq(heightEstimates.incidentId, incidentId))
      .orderBy(desc(heightEstimates.createdAt));
    const pair = await this.pairView(incidentId);
    if (!rows.length) return { height: null, pair };
    return {
      height: {
        ...publicEstimate(rows[0]),
        history: rows.slice(1).map(publicEstimate),
      },
      pair,
    };
  }

  /**
   * 사고 폰의 날것 기압(사고 때·출근 때). 가는 동료 폰이 자기 기압과 직접 견줘 높이 차이를 낸다(기상청 없이도).
   * 위치가 아니라 기압 값만 준다. 볼 수 있는 사람은 height()와 같다.
   */
  private async pairView(incidentId: string) {
    const [row] = await this.db
      .select({
        attendanceId: incidents.attendanceId,
        hpa: incidentPressures.hpa,
        at: incidentPressures.capturedAt,
      })
      .from(incidents)
      .innerJoin(
        incidentPressures,
        eq(incidentPressures.incidentId, incidents.id),
      )
      .where(eq(incidents.id, incidentId))
      .orderBy(desc(incidentPressures.capturedAt))
      .limit(1);
    if (!row) return null;
    const [cal] = row.attendanceId
      ? await this.db
          .select({ hpa: calibrations.phoneHpa, at: calibrations.capturedAt })
          .from(calibrations)
          .where(
            and(
              eq(calibrations.attendanceId, row.attendanceId),
              lte(calibrations.capturedAt, row.at),
            ),
          )
          .orderBy(desc(calibrations.capturedAt))
          .limit(1)
      : [];
    return {
      incident: { hpa: row.hpa, at: row.at.toISOString() },
      checkIn:
        cal?.hpa != null ? { hpa: cal.hpa, at: cal.at.toISOString() } : null,
    };
  }

  private async append(
    incidentId: string,
    values: Omit<
      typeof heightEstimates.$inferInsert,
      'incidentId' | 'createdAt'
    >,
  ) {
    const [latest] = await this.db
      .select()
      .from(heightEstimates)
      .where(eq(heightEstimates.incidentId, incidentId))
      .orderBy(desc(heightEstimates.createdAt))
      .limit(1);
    // 같은 결과를 되풀이해 쌓지 않는다.
    if (
      latest &&
      latest.status === values.status &&
      latest.refined === values.refined &&
      latest.centerM === (values.centerM ?? null) &&
      JSON.stringify(latest.reasons) === JSON.stringify(values.reasons)
    )
      return;
    await this.db
      .insert(heightEstimates)
      .values({ ...values, incidentId, createdAt: new Date() });
  }

  /**
   * 사고 기압이 있으면 추정을 하나 더한다. 기상청 값이 늦으면 최근 값과 추세로 먼저 내고, 정확한 분의 값이 나오면 다시 더한다.
   * 기압이 여럿이면(응답 없음 뒤 새 충격) 가장 늦은 값으로 한다. 사건의 근무도 그때 지금 근무로 바뀐다.
   */
  async estimate(incidentId: string) {
    const [row] = await this.db
      .select({ incident: incidents, pressure: incidentPressures })
      .from(incidents)
      .innerJoin(
        incidentPressures,
        eq(incidentPressures.incidentId, incidents.id),
      )
      .where(eq(incidents.id, incidentId))
      .orderBy(desc(incidentPressures.capturedAt))
      .limit(1);
    if (!row?.incident.attendanceId) {
      if (row)
        await this.append(incidentId, {
          status: 'unavailable',
          reasons: ['no_attendance'],
          refined: false,
        });
      return;
    }
    const { incident, pressure } = row;
    const history = await this.db
      .select()
      .from(calibrations)
      .where(
        and(
          eq(calibrations.attendanceId, incident.attendanceId!),
          lte(calibrations.capturedAt, pressure.capturedAt),
        ),
      )
      .orderBy(desc(calibrations.capturedAt));
    const cal = history.find((c) => c.status === 'ok');
    if (!cal) {
      if (history.some((c) => c.status === 'pending_reference')) return;
      const reason = history[0]
        ? history[0].status === 'no_barometer'
          ? 'no_barometer'
          : history[0].status === 'rejected'
            ? 'calibration_rejected'
            : 'no_reference'
        : 'no_calibration';
      await this.append(incidentId, {
        status: 'unavailable',
        reasons: [reason],
        refined: false,
      });
      return;
    }
    if (!this.client) {
      await this.append(incidentId, {
        calibrationId: cal.id,
        status: 'unavailable',
        reasons: ['disabled'],
        refined: false,
      });
      return;
    }
    const reference = await this.referenceNow(
      incident.siteId,
      cal,
      pressure.capturedAt.valueOf(),
    );
    if (!reference) {
      await this.append(incidentId, {
        calibrationId: cal.id,
        status: 'unavailable',
        reasons: ['reference_missing'],
        refined: false,
      });
      return;
    }
    const result = estimateHeight(
      {
        phoneHpa: cal.phoneHpa!,
        referenceHpa: cal.referenceHpa!,
        at: cal.capturedAt.valueOf(),
        referenceAt: cal.referenceAt!.valueOf(),
        atSite: cal.atSite,
      },
      { hpa: pressure.hpa, at: pressure.capturedAt.valueOf() },
      reference.now,
    );
    if (pressure.spreadHpa > 0.5)
      result.reasons.push('incident_reading_unstable');
    await this.append(incidentId, {
      calibrationId: cal.id,
      status:
        result.status === 'ok' && result.reasons.length
          ? 'low_accuracy'
          : result.status,
      centerM: result.centerM,
      errorM: result.errorM,
      terms: result.terms,
      reasons: result.reasons,
      reference: reference.public,
      refined: reference.now.refined,
    });
  }

  /** 보정과 같은 관측소의 사고 때 값. 보정값이 관측소마다 다르므로 다른 관측소로 바꾸지 않는다 */
  private async referenceNow(siteId: string, cal: Calibration, at: number) {
    const station = cal.station!;
    const rows = await this.series(station.stn, at);
    const hit = this.exact(rows, at);
    const latest = hit ?? rows.filter((r) => r.at <= at).at(-1);
    if (!latest || at - latest.at > STALE_MS) return null;
    const trend = trendHpaPerMin(rows, latest.at);
    const gapMin = hit ? 0 : (at - latest.at) / MIN;
    const stations = await this.stationsFor(siteId).catch(() => []);
    return {
      now: {
        hpa: latest.pa! + (trend ?? 0) * gapMin,
        taC: latest.ta,
        ws10: latest.ws10,
        observedAt: latest.at,
        trend,
        distanceKm: station.distanceKm,
        refined: Boolean(hit),
        fallback: stations.length > 0 && stations[0].stn !== station.stn,
      },
      public: {
        stn: station.stn,
        name: station.name,
        distanceKm: station.distanceKm,
        observedAt: new Date(latest.at).toISOString(),
        lagSeconds: Math.round((at - latest.at) / 1000),
        refined: Boolean(hit),
      },
    };
  }

  /** 발표 대기 보정과 아직 정확한 분의 값이 아닌 추정을 다시 본다(하루 안). WeatherWorker가 부른다 */
  async processPending() {
    if (!this.client) return;
    const since = new Date(Date.now() - DAY);
    const pending = await this.db
      .select()
      .from(calibrations)
      .where(
        and(
          eq(calibrations.status, 'pending_reference'),
          gt(calibrations.createdAt, since),
        ),
      )
      // 풀리지 않는 오래된 것이 새 것을 막지 않게 새 것부터 본다.
      .orderBy(desc(calibrations.createdAt))
      .limit(20);
    for (const cal of pending) {
      const done = await this.withReference(cal, cal.siteId);
      if (done.status !== 'ok') continue;
      // 폰 값은 그대로 두고 기상청 값만 채운다.
      await this.db
        .update(calibrations)
        .set({
          station: done.station,
          referenceHpa: done.referenceHpa,
          referenceAt: done.referenceAt,
          referenceTa: done.referenceTa,
          offsetHpa: done.offsetHpa,
          status: 'ok',
          reason: null,
        })
        .where(
          and(
            eq(calibrations.id, cal.id),
            eq(calibrations.status, 'pending_reference'),
          ),
        );
    }
    await this.db
      .update(calibrations)
      .set({ status: 'no_reference', reason: 'reference_missing' })
      .where(
        and(
          eq(calibrations.status, 'pending_reference'),
          lte(calibrations.createdAt, since),
        ),
      );
    // 정확한 분의 값으로 낸 추정이 그 기압이 온 뒤에 없으면 다시 본다.
    const recent = await this.db
      .select({ id: incidentPressures.incidentId })
      .from(incidentPressures)
      .leftJoin(
        heightEstimates,
        and(
          eq(heightEstimates.incidentId, incidentPressures.incidentId),
          eq(heightEstimates.refined, true),
          gte(heightEstimates.createdAt, incidentPressures.createdAt),
        ),
      )
      .where(
        and(gt(incidentPressures.createdAt, since), isNull(heightEstimates.id)),
      )
      .groupBy(incidentPressures.incidentId)
      .orderBy(sql`max(${incidentPressures.createdAt}) desc`)
      .limit(20);
    // 한 사건이 실패해도 나머지는 이번 주기에 본다.
    for (const { id } of recent)
      try {
        await this.estimate(id);
      } catch {
        this.logger.warn('높이 추정을 다음 주기로 미룹니다.');
      }
  }

  // ---- 시험용 기준 기압 ----

  async pressureSeries(
    userId: string,
    siteId: string,
    from: number,
    to: number,
  ) {
    await requireSiteMember(this.db, siteId, userId);
    if (!(to > from) || to - from > DAY) throw new BadRequestException();
    const stations = await this.stationsFor(siteId).catch(() => []);
    const station = stations[0];
    if (!station || !this.client) return { station: null, readings: [] };
    const raw = await this.client.minutes(station.stn, from, to);
    const kept = new Set(qualityFilter(raw));
    return {
      station: {
        stn: station.stn,
        name: station.name,
        distanceKm: station.distanceKm,
      },
      readings: raw.map((r) => ({
        observedAt: new Date(r.at).toISOString(),
        pa: r.pa,
        ta: r.ta,
        ws10: r.ws10,
        valid: kept.has(r),
      })),
    };
  }
}

function publicCalibration(c: Calibration) {
  return {
    id: c.id,
    status: c.status,
    reason: c.reason,
    offsetHpa: c.offsetHpa,
    station: c.station
      ? {
          stn: c.station.stn,
          name: c.station.name,
          distanceKm: c.station.distanceKm,
        }
      : null,
    referenceAt: c.referenceAt?.toISOString() ?? null,
    atSite: c.atSite,
    capturedAt: c.capturedAt.toISOString(),
  };
}

function publicEstimate(e: Estimate) {
  const known = e.centerM !== null && e.errorM !== null;
  return {
    status: e.status,
    basis: 'check_in' as const,
    centerM: e.centerM,
    errorM: e.errorM,
    fromM: known ? Math.round((e.centerM! - e.errorM!) * 100) / 100 : null,
    toM: known ? Math.round((e.centerM! + e.errorM!) * 100) / 100 : null,
    terms: e.terms,
    reasons: e.reasons,
    reference: e.reference,
    refined: e.refined,
    createdAt: e.createdAt.toISOString(),
  };
}
