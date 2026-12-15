/**
 * 기상청 현지기압을 기준으로 한 폰 높이 추정. 설계와 오차 근거는 docs/설계-층-추정.md 7장.
 *
 * 보정값 = 폰 기압(출근) − 기상청 기압(출근). 폰마다 다른 기본 오차와 관측소·출근한 곳의 고도 차가 여기에 들어간다.
 * 사고 때 "출근한 곳"에서 폰이 읽을 기압 = 기상청 기압(지금) + 보정값. 출근 뒤의 날씨 변화는 기상청 값이 지운다.
 * 높이는 기압 고도 공식(기온은 같은 관측소의 TA)으로 바꾼다. 8.3m/hPa는 15℃ 지상 근처 값이고 기온에 따라 약 7.6~8.8로 바뀐다.
 *
 * 오차 항목은 모두 실측 전 가정값이다. 학교 건물 시험(docs/시험-기압-높이.md)으로 고친다. 결과는 항상 시스템 추정이다.
 */

/** 건조공기 기체상수 / 중력가속도 (m/K) */
const RD_OVER_G = 287.05 / 9.80665;
const KELVIN = 273.15;
const DEFAULT_TA_C = 15;

/** 폰 기압을 몇 초 중앙값으로 읽었을 때의 순간 오차(m). 앱 FloorEstimate.SINGLE_SENSOR_M과 같은 값 */
export const SENSOR_M = 0.5;
/** 기상청 현지기압의 해상도(hPa). 12/9 실제 응답에서 0.1hPa 단위로 확인했다 */
export const RESOLUTION_HPA = 0.1;
/** 출근 뒤 폰 기압계가 흘러가는 양(m/시간). 체온·햇빛. 앱 FloorEstimate.DRIFT_M_PER_H와 같은 값 */
export const DRIFT_M_PER_H = 0.5;
/** 출근 때 폰을 든 높이(손·주머니) 차이(m) */
export const POSTURE_M = 0.5;
/** 관측소와 현장의 기압 차이가 출근 뒤 바뀌는 양(hPa, 10km·1시간당). 가정값 */
export const SPATIAL_HPA_PER_10KM_PER_H = 0.03;
/** 기압 추세를 모를 때 쓰는 변화량(hPa/분). 시간당 약 0.6hPa */
export const DEFAULT_TREND_HPA_PER_MIN = 0.01;
/** 이 풍속(m/s)부터 바람에 따른 순간 압력을 오차에 더한다 */
export const WIND_FROM_MS = 5;
/** 이 풍속부터 정확도 낮음 */
export const WINDY_MS = 8;
/** 기상청 값이 이보다 늦으면 정확도 낮음(분) */
export const LATE_MIN = 10;
/** 관측소가 이보다 멀면 정확도 낮음(km) */
export const FAR_KM = 15;
/** 범위 폭이 이보다 넓으면 숫자를 말하지 않는다(m). 앱 FloorEstimate.MAX_SPAN_M과 같은 값 */
export const MAX_SPAN_M = 12;

/** p(hPa), 기온(℃)에서 1hPa가 몇 m인지 */
export function metersPerHpa(pHpa: number, taC: number | null) {
  return (RD_OVER_G * ((taC ?? DEFAULT_TA_C) + KELVIN)) / pHpa;
}

/** 기준 기압(refHpa)인 높이보다 p(hPa)인 곳이 몇 m 위인지 */
export function heightAbove(refHpa: number, pHpa: number, taC: number | null) {
  return RD_OVER_G * ((taC ?? DEFAULT_TA_C) + KELVIN) * Math.log(refHpa / pHpa);
}

export type CalibrationInput = {
  phoneHpa: number;
  referenceHpa: number;
  /** 폰이 읽은 시각(ms) */
  at: number;
  /** 기상청 값의 시각(ms) */
  referenceAt: number;
  atSite: boolean;
};

export type ReferenceNow = {
  /** 관측소 현지기압(hPa). 늦은 값이면 추세로 사고 시각까지 늘린 값 */
  hpa: number;
  taC: number | null;
  ws10: number | null;
  observedAt: number;
  /** hPa/분. 모르면 null */
  trend: number | null;
  distanceKm: number;
  /** 정확한 분의 값인지 */
  refined: boolean;
  /** 현장의 첫 관측소가 아니라 대체 관측소인지 */
  fallback: boolean;
};

export type HeightResult = {
  status: 'ok' | 'low_accuracy' | 'too_wide';
  centerM: number;
  errorM: number;
  terms: Record<string, number>;
  reasons: string[];
};

const round = (n: number) => Math.round(n * 100) / 100;

/** 출근한 곳보다 사고 폰이 몇 m 위인지(음수면 아래)와 오차 */
export function estimateHeight(
  cal: CalibrationInput,
  phone: { hpa: number; at: number },
  ref: ReferenceNow,
): HeightResult {
  const offset = cal.phoneHpa - cal.referenceHpa;
  const expectedAtCheckIn = ref.hpa + offset;
  const center = heightAbove(expectedAtCheckIn, phone.hpa, ref.taC);
  const scale = metersPerHpa(phone.hpa, ref.taC);
  const hours = Math.max(0, phone.at - cal.at) / 3_600_000;
  const trend = Math.abs(ref.trend ?? DEFAULT_TREND_HPA_PER_MIN);
  const lagMin =
    Math.abs(phone.at - ref.observedAt) / 60_000 +
    Math.abs(cal.at - cal.referenceAt) / 60_000;
  const wind = ref.ws10 ?? 0;
  const terms: Record<string, number> = {
    sensor: SENSOR_M,
    // 출근 때와 지금, 기상청 값 두 개의 반올림 오차
    resolution: (RESOLUTION_HPA / 2) * Math.SQRT2 * scale,
    lag: trend * lagMin * scale,
    spatial: SPATIAL_HPA_PER_10KM_PER_H * (ref.distanceKm / 10) * hours * scale,
    drift: DRIFT_M_PER_H * hours,
    posture: POSTURE_M,
    // 바람에 따른 순간 압력(½ρv²)의 절반을 폰이 받는다고 본다. 가정값
    wind:
      wind >= WIND_FROM_MS ? ((0.5 * 0.5 * 1.2 * wind ** 2) / 100) * scale : 0,
    scale: ref.taC === null ? 0.05 * Math.abs(center) : 0,
  };
  const error = Object.values(terms).reduce((a, b) => a + b, 0);
  const reasons: string[] = [];
  if (!cal.atSite) reasons.push('check_in_place_unverified');
  if (lagMin > LATE_MIN) reasons.push('reference_late');
  if (ref.distanceKm > FAR_KM) reasons.push('station_far');
  if (ref.fallback) reasons.push('fallback_station');
  if (wind >= WINDY_MS) reasons.push('windy');
  if (ref.trend === null) reasons.push('trend_unknown');
  const status =
    error * 2 > MAX_SPAN_M
      ? 'too_wide'
      : reasons.length
        ? 'low_accuracy'
        : 'ok';
  return {
    status,
    centerM: round(center),
    errorM: round(error),
    terms: Object.fromEntries(
      Object.entries(terms).map(([k, v]) => [k, round(v)]),
    ),
    reasons,
  };
}

/** 폰 값 검사. 몇 초 동안 0.3hPa(약 2.5m) 넘게 흔들렸으면 주머니에 넣고 빼거나 걷던 중으로 보고 쓰지 않는다 */
export const MAX_SPREAD_HPA = 0.3;
export const MIN_SAMPLES = 3;
export function phoneReadingProblem(input: {
  hpa: number;
  samples: number;
  spreadHpa: number;
}) {
  if (!(input.hpa >= 300 && input.hpa <= 1100)) return 'out_of_range';
  if (input.samples < MIN_SAMPLES) return 'too_few_samples';
  if (input.spreadHpa > MAX_SPREAD_HPA) return 'unstable';
  return null;
}
