import { sql } from 'drizzle-orm';
import {
  boolean,
  check,
  doublePrecision,
  index,
  integer,
  jsonb,
  pgTable,
  primaryKey,
  text,
  timestamp,
  uuid,
} from 'drizzle-orm/pg-core';
import { attendances, sites, users } from './schema.js';
import { incidents } from './incident-schema.js';

const time = (name: string) => timestamp(name, { withTimezone: true });

/** 기상청 관측소 하나. 현장에서 가까운 순서로 저장한다. */
export type WeatherStation = {
  stn: number;
  name: string;
  latitude: number;
  longitude: number;
  /** 지점 해발고도(m, 지점정보 HT). 기압계 높이가 아니다. 모르면 null */
  elevationM: number | null;
  distanceKm: number;
};

/** 현장마다 한 번 고른 기압 관측소(가까운 순서 최대 3곳). 첫 곳을 쓰고 나머지는 대체 경로다. */
export const siteWeatherStations = pgTable('site_weather_stations', {
  siteId: uuid('site_id')
    .primaryKey()
    .references(() => sites.id, { onDelete: 'cascade' }),
  stations: jsonb('stations').$type<WeatherStation[]>().notNull(),
  selectedAt: time('selected_at').notNull(),
});

export const calibrationStatuses = [
  'ok',
  'pending_reference',
  'no_reference',
  'rejected',
  'no_barometer',
] as const;

/**
 * 출근 때 폰 기압과 기상청 현지기압의 차이(보정값). 같은 출근에 다시 보내면 새 줄을 더한다(앞 줄은 고치지 않음).
 * 폰 기압은 작업자 위치가 아니다. 기상청에는 관측소 번호와 시각만 보낸다.
 */
export const barometerCalibrations = pgTable(
  'barometer_calibrations',
  {
    id: uuid('id').defaultRandom().primaryKey(),
    attendanceId: uuid('attendance_id')
      .notNull()
      .references(() => attendances.id, { onDelete: 'cascade' }),
    userId: uuid('user_id')
      .notNull()
      .references(() => users.id, { onDelete: 'cascade' }),
    siteId: uuid('site_id')
      .notNull()
      .references(() => sites.id, { onDelete: 'cascade' }),
    available: boolean('available').notNull(),
    phoneHpa: doublePrecision('phone_hpa'),
    samples: integer('samples'),
    spreadHpa: doublePrecision('spread_hpa'),
    capturedAt: time('captured_at').notNull(),
    /** 출근 위치가 현장 안이었는지. 현장 밖·미확인이면 높이 기준이 지상이라는 보장이 없다 */
    atSite: boolean('at_site').notNull(),
    station: jsonb('station').$type<WeatherStation>(),
    referenceHpa: doublePrecision('reference_hpa'),
    referenceAt: time('reference_at'),
    referenceTa: doublePrecision('reference_ta'),
    offsetHpa: doublePrecision('offset_hpa'),
    status: text('status', { enum: calibrationStatuses }).notNull(),
    reason: text('reason'),
    createdAt: time('created_at').notNull(),
  },
  (t) => [
    index('barometer_calibrations_attendance_idx').on(
      t.attendanceId,
      t.capturedAt,
    ),
    index('barometer_calibrations_pending_idx').on(t.status, t.createdAt),
    check(
      'barometer_calibrations_phone',
      sql`${t.phoneHpa} IS NULL OR ${t.phoneHpa} BETWEEN 300 AND 1100`,
    ),
  ],
);

/** 사고 폰이 충격 뒤 읽은 기압. 사건마다 한 번(다시 보내면 처음 값 유지) */
/**
 * 사고 뒤 폰 기압. 같은 읽은 값(capturedAt)을 다시 보내면 처음 값을 둔다.
 * 응답 없음 사건에 새 충격이 오면 사건은 그대로 이어지므로, 새 충격의 기압은 줄을 덧붙이고 추정은 가장 늦은 값으로 한다.
 */
export const incidentPressures = pgTable(
  'incident_pressures',
  {
    incidentId: uuid('incident_id')
      .notNull()
      .references(() => incidents.id, { onDelete: 'cascade' }),
    hpa: doublePrecision('hpa').notNull(),
    samples: integer('samples').notNull(),
    spreadHpa: doublePrecision('spread_hpa').notNull(),
    capturedAt: time('captured_at').notNull(),
    createdAt: time('created_at').notNull(),
  },
  (t) => [
    primaryKey({ columns: [t.incidentId, t.capturedAt] }),
    check('incident_pressures_hpa', sql`${t.hpa} BETWEEN 300 AND 1100`),
  ],
);

export type HeightTerms = Record<string, number>;
export type HeightReference = {
  stn: number;
  name: string;
  distanceKm: number;
  observedAt: string;
  lagSeconds: number;
  refined: boolean;
};

export const heightStatuses = [
  'ok',
  'low_accuracy',
  'too_wide',
  'unavailable',
] as const;

/** 높이 추정. 고치지 않고 더한다(정확한 분의 기상청 값이 나오면 새 줄). 항상 시스템 추정이다. */
export const heightEstimates = pgTable(
  'height_estimates',
  {
    id: uuid('id').defaultRandom().primaryKey(),
    incidentId: uuid('incident_id')
      .notNull()
      .references(() => incidents.id, { onDelete: 'cascade' }),
    calibrationId: uuid('calibration_id').references(
      () => barometerCalibrations.id,
      { onDelete: 'set null' },
    ),
    status: text('status', { enum: heightStatuses }).notNull(),
    centerM: doublePrecision('center_m'),
    errorM: doublePrecision('error_m'),
    terms: jsonb('terms').$type<HeightTerms>(),
    reasons: jsonb('reasons').$type<string[]>().notNull(),
    reference: jsonb('reference').$type<HeightReference>(),
    refined: boolean('refined').notNull(),
    createdAt: time('created_at').notNull(),
  },
  (t) => [index('height_estimates_incident_idx').on(t.incidentId, t.createdAt)],
);
