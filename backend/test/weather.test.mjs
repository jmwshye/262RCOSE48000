import 'reflect-metadata';
import assert from 'node:assert/strict';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { createServer } from 'node:http';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { NestFactory } from '@nestjs/core';
import { drizzle } from 'drizzle-orm/node-postgres';
import { migrate } from 'drizzle-orm/node-postgres/migrator';
import { Pool } from 'pg';
import {
  estimateHeight,
  heightAbove,
  metersPerHpa,
  phoneReadingProblem,
} from '../dist/weather/height.js';
import {
  kstToMs,
  msToKst,
  nearestStations,
  parseMinuteData,
  parseStations,
  qualityFilter,
  trendHpaPerMin,
} from '../dist/weather/kma-format.js';
import { KmaClient } from '../dist/weather/kma.client.js';

const MIN = 60_000;

test('기상청 시각은 한국 시각(분 단위)으로 주고받는다', () => {
  assert.equal(kstToMs('202612081200'), Date.parse('2026-12-08T03:00:00Z'));
  assert.equal(msToKst(Date.parse('2026-12-08T03:00:59Z')), '202612081200');
  assert.equal(kstToMs('2026-12-08'), null);
});

test('매분자료는 머리줄 이름으로 읽고, 없으면 명세 순서로 읽는다', () => {
  // 12/9 실제 응답(disp=1)과 같은 모양: 설명 줄, 두 줄 머리(STN 아래 ID), 쉼표, 줄 끝의 =
  const withHeader = [
    '#START7777',
    '#  PA     : 1분 평균 현지기압 (hPa) ',
    '#  *) -50 이하면 관측이 없거나, 에러처리된 것을 표시 ',
    '# YYMMDDHHMI   STN    WD1    WS1    WDS    WSS   WD10   WS10     TA     RE RN-15m RN-60m RN-12H RN-DAY     HM     PA     PS     TD',
    '#        KST    ID    deg    m/s    deg    m/s    deg    m/s      C      1     mm     mm     mm     mm      %    hPa    hPa     C',
    '202612081201,401,270.1,2.1,280.0,4.0,265.0,3.2,4.5,-99.9,0.0,0.0,0.0,0.5,40.0,1011.3,1015.2,-8.1,=',
    '202612081200,401,270.1,2.1,280.0,4.0,265.0,3.2,-99.9,-99.9,0.0,0.0,0.0,0.5,40.0,-99.9,1015.2,-8.1,=',
    '#7777END',
  ].join('\n');
  const rows = parseMinuteData(withHeader);
  assert.equal(rows.length, 2);
  // 시각 순서로 정렬하고, 결측(-50 이하, 예: -99.9)은 null로 둔다.
  assert.equal(rows[0].stn, 401);
  assert.equal(rows[0].pa, null);
  assert.equal(rows[0].ta, null);
  assert.equal(rows[1].pa, 1011.3);
  assert.equal(rows[1].ta, 4.5);
  assert.equal(rows[1].ws10, 3.2);
  // 머리줄 없는 고정폭(공백 구분)
  const plain =
    '202612081202   401  270.1  2.1  280.0  4.0  265.0  3.2  4.6  0  0  0  0  0  40.0  1011.2  1015.1  -8.0';
  const [one] = parseMinuteData(plain);
  assert.equal(one.stn, 401);
  assert.equal(one.pa, 1011.2);
});

// 12/9 실제 지점정보 응답의 머리줄. 두 줄로 나뉜 이름(STN/ID, LAU/ID, STN/AD)을 글자 위치로 붙인다.
const STATION_HEADER = [
  '#START7777',
  '#   STN_ID : 지점번호',
  '#      LON : 경도(degree) / LAT : 위도(degree)',
  '# STN           LON           LAT STN_SP          HT     HT_WD  LAU STN STN_KO               STN_EN               FCT_ID   LAW_ID    BASIN LAW_ADDR',
  '#  ID         degee        degree --------         m         m   ID  AD -------------------- -------------------- -------- ---------- ---- ----------',
];
// 실제 응답처럼 고정폭으로 맞춘 가상 지점 줄
const stationRow = (stn, lon, lat, ht, name) =>
  `${String(stn).padStart(5)}  ${lon.toFixed(8)}   ${lat.toFixed(8)} 41211110 ${ht.toFixed(2).padStart(11)}     10.00 4111 109 ${name.padEnd(20)} ----                 11B10101 1111017800  101 가상시 가상동`;

test('기상청: 빈 분이 있는 지난 구간은 짧게만 두고, 응답이 없으면 30초 동안 바로 실패로 본다', async () => {
  let now = Date.parse('2026-12-08T05:00:00Z');
  const from = Date.parse('2026-12-08T03:00:00Z');
  const line = (at, pa) =>
    `${msToKst(at)},401,270.1,2.1,280.0,4.0,265.0,3.2,4.5,-99.9,0.0,0.0,0.0,0.5,40.0,${pa},1015.2,-8.1,=`;
  let filled = false;
  let down = false;
  let calls = 0;
  const fetcher = async () => {
    calls++;
    if (down) throw new Error('timeout');
    // 처음에는 가운데 분(03:01)이 아직 비어 있고, 나중에 채워진다.
    const body = [
      line(from, 1011.3),
      line(from + MIN, filled ? 1011.2 : -99.9),
      line(from + 2 * MIN, 1011.1),
    ].join('\n');
    return new Response(body, { headers: { 'content-type': 'text/plain' } });
  };
  const client = new KmaClient(
    'fake',
    'http://kma.test',
    fetcher,
    () => now,
    async () => {},
  );
  const first = await client.minutes(401, from, from + 2 * MIN);
  assert.equal(first[1].pa, null);
  // 두 시간 전 구간이라도 빈 분이 있으면 하루 동안 두지 않는다. 1분 뒤 다시 물으면 채워진 값을 받는다.
  filled = true;
  now += MIN;
  assert.equal((await client.minutes(401, from, from + 2 * MIN))[1].pa, 1011.2);
  // 다 채워진 구간은 오래 둔다.
  now += MIN;
  const before = calls;
  await client.minutes(401, from, from + 2 * MIN);
  assert.equal(calls, before);
  // 기상청이 응답하지 않으면 한 번은 세 번까지 시도하고, 그 뒤 30초는 묻지 않고 바로 실패로 본다.
  down = true;
  await assert.rejects(
    client.minutes(401, from + 3 * MIN, from + 4 * MIN),
    /KMA request failed/,
  );
  const tried = calls;
  await assert.rejects(
    client.minutes(401, from + 5 * MIN, from + 6 * MIN),
    /KMA request failed/,
  );
  assert.equal(calls, tried);
  down = false;
  now += 30_001;
  assert.equal(
    (await client.minutes(401, from + 5 * MIN, from + 6 * MIN)).length,
    3,
  );
});

test('지점정보는 두 줄 머리를 붙여 읽고 가까운 순서로 고른다', () => {
  const text = [
    ...STATION_HEADER,
    stationRow(401, 127.01, 37.51, 30.5, '가동'),
    stationRow(402, 127.0, 37.6, 20.25, '나동'),
    stationRow(403, 127.1, 37.6, 40, '다동'),
    '#7777END',
  ].join('\n');
  const stations = parseStations(text);
  assert.deepEqual(
    stations.map((s) => [s.stn, s.name, s.elevationM]),
    [
      [401, '가동', 30.5],
      [402, '나동', 20.25],
      [403, '다동', 40],
    ],
  );
  // 머리줄이 없으면 실제 응답의 열 순서로 읽는다.
  const [bare] = parseStations(stationRow(401, 127.01, 37.51, 30.5, '가동'));
  assert.equal(bare.name, '가동');
  assert.equal(bare.elevationM, 30.5);
  const near = nearestStations({ latitude: 37.5, longitude: 127 }, stations, 3);
  assert.deepEqual(
    near.map((s) => s.stn),
    [401, 402, 403],
  );
  assert.ok(near[0].distanceKm > 1 && near[0].distanceKm < 2);
});

test('품질 검사: 1분에 1hPa 넘게 튄 값과 결측을 뺀다', () => {
  const at = (m) => Date.parse('2026-12-08T03:00:00Z') + m * MIN;
  const rows = [1011.0, 1011.0, 1013.5, 1011.1, null, 1011.1].map((pa, i) => ({
    at: at(i),
    stn: 1,
    pa,
    ta: 5,
    ws10: 1,
  }));
  assert.deepEqual(
    qualityFilter(rows).map((r) => r.pa),
    [1011.0, 1011.0, 1011.1, 1011.1],
  );
  const falling = Array.from({ length: 10 }, (_, i) => ({
    at: at(i),
    stn: 1,
    pa: 1012 - 0.01 * i,
    ta: 5,
    ws10: 1,
  }));
  assert.ok(Math.abs(trendHpaPerMin(falling, at(9)) + 0.01) < 1e-9);
  assert.equal(trendHpaPerMin(falling.slice(0, 3), at(2)), null);
});

test('높이: 보정값으로 폰 오차를 지우고 기상청 값으로 날씨 변화를 지운다', () => {
  // 15℃ 지상 근처에서 1hPa ≈ 8.4m. 기온이 높으면 1hPa가 더 높다.
  assert.ok(Math.abs(metersPerHpa(1013.25, 15) - 8.32) < 0.02);
  assert.ok(metersPerHpa(1013.25, 30) > metersPerHpa(1013.25, -10));
  assert.ok(Math.abs(heightAbove(1010, 1010, 15)) < 1e-9);
  const t0 = Date.parse('2026-12-08T00:00:00Z');
  const cal = {
    phoneHpa: 1010.0,
    referenceHpa: 1012.0,
    at: t0,
    referenceAt: t0,
    atSite: true,
  };
  const ref = {
    hpa: 1011.0,
    taC: 15,
    ws10: 2,
    observedAt: t0 + 30 * MIN,
    trend: 0,
    distanceKm: 3,
    refined: true,
    fallback: false,
  };
  // 날씨로 기상청이 1hPa 내려갔고 폰은 그보다 3.6hPa 더 낮다 → 약 30m 위
  const up = estimateHeight(cal, { hpa: 1005.4, at: t0 + 30 * MIN }, ref);
  assert.ok(Math.abs(up.centerM - 30.15) < 0.1, String(up.centerM));
  assert.equal(up.status, 'ok');
  assert.ok(up.errorM > 1.5 && up.errorM < 2.5, String(up.errorM));
  // 같은 높이에 있으면(폰도 날씨만큼 1hPa 내려감) 0m
  const flat = estimateHeight(cal, { hpa: 1009.0, at: t0 + 30 * MIN }, ref);
  assert.ok(Math.abs(flat.centerM) < 0.01);
  // 시간이 지나면 폰 흐름·관측소 차이로 범위가 넓어진다. 12m를 넘으면 숫자를 말하지 않는다.
  const late = estimateHeight(
    cal,
    { hpa: 1005.4, at: t0 + 12 * 3600_000 },
    {
      ...ref,
      distanceKm: 20,
    },
  );
  assert.equal(late.status, 'too_wide');
  // 출근 위치 미확인·바람·늦은 기상청 값은 정확도 낮음으로 이유와 함께 남긴다.
  const rough = estimateHeight(
    { ...cal, atSite: false },
    { hpa: 1005.4, at: t0 + 30 * MIN },
    { ...ref, ws10: 9, observedAt: t0 + 15 * MIN, trend: 0.005 },
  );
  assert.equal(rough.status, 'low_accuracy');
  assert.deepEqual(rough.reasons, [
    'check_in_place_unverified',
    'reference_late',
    'windy',
  ]);
  assert.ok(rough.terms.wind > 1 && rough.terms.lag > 0.5);
  // 기온을 모르면 고도 공식의 축척 오차(5%)를 더한다.
  const noTa = estimateHeight(
    cal,
    { hpa: 1005.4, at: t0 + 30 * MIN },
    {
      ...ref,
      taC: null,
    },
  );
  assert.ok(noTa.terms.scale > 1.4);
});

test('폰 값이 흔들리거나 적으면 보정으로 쓰지 않는다', () => {
  assert.equal(
    phoneReadingProblem({ hpa: 1010, samples: 20, spreadHpa: 0.05 }),
    null,
  );
  assert.equal(
    phoneReadingProblem({ hpa: 1010, samples: 20, spreadHpa: 0.5 }),
    'unstable',
  );
  assert.equal(
    phoneReadingProblem({ hpa: 1010, samples: 2, spreadHpa: 0 }),
    'too_few_samples',
  );
  assert.equal(
    phoneReadingProblem({ hpa: 200, samples: 20, spreadHpa: 0 }),
    'out_of_range',
  );
});

const testDatabaseUrl = process.env.TEST_DATABASE_URL;

test(
  '기상청 기준 높이 추정 PostgreSQL 통합 검사(가짜 기상청)',
  {
    skip: testDatabaseUrl ? false : 'TEST_DATABASE_URL 지정 시 실행',
    timeout: 120_000,
  },
  async (t) => {
    const { AppModule } = await import('../dist/app.module.js');
    const { IncidentWorker } =
      await import('../dist/incidents/incident.worker.js');
    const { WeatherWorker } = await import('../dist/weather/weather.worker.js');
    const { WeatherService } =
      await import('../dist/weather/weather.service.js');
    const dbName = decodeURIComponent(
      new URL(testDatabaseUrl).pathname.slice(1),
    );
    assert.ok(dbName.endsWith('_test'), '이름이 _test로 끝나는 별도 DB만 사용');
    const db = new Pool({
      connectionString: testDatabaseUrl,
      connectionTimeoutMillis: 5000,
    });
    const saved = Object.fromEntries(
      [
        'DATABASE_URL',
        'KMA_PRESSURE_ENABLED',
        'KMA_AUTH_KEY',
        'KMA_BASE_URL',
      ].map((k) => [k, process.env[k]]),
    );

    // 가짜 기상청. 받은 질의 이름을 모두 남겨 위치·기압이 나가지 않는지 본다.
    const now = Date.now();
    const minute = (ms) => Math.floor(ms / MIN) * MIN;
    const series = new Map(); // stn -> Map(minuteMs -> pa)
    const fill = (stn, from, to, pa) => {
      const m = series.get(stn) ?? new Map();
      for (let at = minute(from); at <= to; at += MIN) m.set(at, pa);
      series.set(stn, m);
    };
    const asked = [];
    const kma = createServer((req, res) => {
      const url = new URL(req.url, 'http://x');
      asked.push([url.pathname, [...url.searchParams.keys()].sort().join(',')]);
      if (url.searchParams.get('authKey') !== 'fake-test-key') {
        res.writeHead(401).end();
        return;
      }
      if (url.pathname.endsWith('/stn_inf.php')) {
        // 실제처럼 EUC-KR로 보낸다. 지점 이름: 가지점·나지점·다지점
        const eucKr = {
          901: [0xb0, 0xa1, 0xc1, 0xf6, 0xc1, 0xa1],
          902: [0xb3, 0xaa, 0xc1, 0xf6, 0xc1, 0xa1],
          903: [0xb4, 0xd9, 0xc1, 0xf6, 0xc1, 0xa1],
        };
        const rows = [
          [901, 127.01, 37.51, 30],
          [902, 127.0, 37.5, 20],
          [903, 127.1, 37.6, 40],
        ].flatMap(([stn, lon, lat, ht]) => {
          const [before, after] = stationRow(stn, lon, lat, ht, '@').split('@');
          return [
            Buffer.from(before),
            Buffer.from(eucKr[stn]),
            Buffer.from(after.replace('가상시 가상동', 'X') + '\n'),
          ];
        });
        res.writeHead(200, { 'content-type': 'text/plain;charset=EUC-KR' });
        res.end(
          Buffer.concat([
            Buffer.from(STATION_HEADER.slice(3).join('\n') + '\n'),
            ...rows,
          ]),
        );
        return;
      }
      const stn = Number(url.searchParams.get('stn'));
      const from = kstToMs(url.searchParams.get('tm1'));
      const to = kstToMs(url.searchParams.get('tm2'));
      const lines = [
        '# YYMMDDHHMI   STN    WD1    WS1    WDS    WSS   WD10   WS10     TA     RE RN-15m RN-60m RN-12H RN-DAY     HM     PA     PS     TD',
        '#        KST    ID    deg    m/s    deg    m/s    deg    m/s      C      1     mm     mm     mm     mm      %    hPa    hPa     C',
      ];
      for (const [at, pa] of [...(series.get(stn) ?? new Map())].sort(
        (a, b) => a[0] - b[0],
      ))
        if (at >= from && at <= to)
          lines.push(
            `${msToKst(at)},${stn},0,1,0,2,0,2.0,15.0,0,0,0,0,0,50,${pa},${pa + 4},0,=`,
          );
      res.end(lines.join('\n'));
    });
    await new Promise((r) => kma.listen(0, '127.0.0.1', r));

    const ids = [];
    const siteId = randomUUID();
    // 좌표가 없는 현장(관측소를 고를 수 없음)
    const bareSiteId = randomUUID();
    const siteIds = [siteId, bareSiteId];
    let app;
    t.after(async () => {
      try {
        await app?.close();
        await db.query('DELETE FROM incidents WHERE site_id=ANY($1::uuid[])', [
          siteIds,
        ]);
        await db.query(
          'DELETE FROM attendances WHERE site_id=ANY($1::uuid[])',
          [siteIds],
        );
        await db.query('DELETE FROM sites WHERE id=ANY($1::uuid[])', [siteIds]);
        await db.query('DELETE FROM users WHERE id=ANY($1::uuid[])', [ids]);
      } finally {
        await db.end();
        kma.close();
        for (const [k, v] of Object.entries(saved))
          if (v === undefined) delete process.env[k];
          else process.env[k] = v;
      }
    });
    await migrate(drizzle(db), {
      migrationsFolder: fileURLToPath(new URL('../drizzle', import.meta.url)),
    });
    process.env.DATABASE_URL = testDatabaseUrl;
    process.env.KMA_PRESSURE_ENABLED = 'true';
    process.env.KMA_AUTH_KEY = 'fake-test-key';
    process.env.KMA_BASE_URL = `http://127.0.0.1:${kma.address().port}`;
    t.mock.method(IncidentWorker.prototype, 'onModuleInit', () => {});
    t.mock.method(WeatherWorker.prototype, 'onModuleInit', () => {});
    app = await NestFactory.create(AppModule, { logger: false });
    await app.listen(0, '127.0.0.1');
    const base = await app.getUrl();
    const weather = app.get(WeatherService);

    async function user(name) {
      const id = randomUUID();
      const token = randomBytes(32).toString('base64url');
      ids.push(id);
      await db.query(
        'INSERT INTO users(id,name,email,password_hash) values ($1,$2,$3,$4)',
        [id, name, id + '@example.com', 'unused'],
      );
      await db.query(
        "INSERT INTO sessions(token_hash,user_id,expires_at) values ($1,$2,now()+interval '1 day')",
        [createHash('sha256').update(token).digest('hex'), id],
      );
      return { id, token };
    }
    async function req(person, path, method = 'GET', body) {
      const response = await fetch(base + path, {
        method,
        headers: {
          Authorization: 'Bearer ' + person.token,
          ...(body ? { 'Content-Type': 'application/json' } : {}),
        },
        body: body && JSON.stringify(body),
        signal: AbortSignal.timeout(15000),
      });
      return {
        status: response.status,
        data: await response.json().catch(() => null),
      };
    }
    async function ok(person, path, method = 'GET', body) {
      const { status, data } = await req(person, path, method, body);
      assert.ok(
        status >= 200 && status < 300,
        `${method} ${path} ${status} ${JSON.stringify(data)}`,
      );
      return data;
    }

    const worker = await user('검사 작업자');
    const foreman = await user('검사 반장');
    const stranger = await user('다른 사람');
    await db.query(
      'insert into sites(id,name,code,foreman_user_id,latitude,longitude) values($1,$2,$3,$4,37.5,127.0)',
      [siteId, '검사 현장', 'W' + siteId.slice(0, 7).toUpperCase(), foreman.id],
    );
    await db.query(
      "insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'목공','A동 2층')",
      [siteId, worker.id],
    );
    const workDate = new Date(now + 9 * 3600_000).toISOString().slice(0, 10);
    const {
      rows: [attendance],
    } = await db.query(
      "insert into attendances(user_id,site_id,work_date,checked_in_at,zone,location_status) values($1,$2,$3,$4,'A동 2층','inside') returning id",
      [worker.id, siteId, workDate, new Date(now - 60 * MIN)],
    );

    // 관측소 901(가까움)과 903은 기압을 낸다. 902는 기압계 높이도 자료도 없다. 발표는 3분 늦다.
    fill(901, now - 120 * MIN, now - 51 * MIN, 1012.0);
    fill(901, now - 50 * MIN, now - 3 * MIN, 1011.0);
    fill(903, now - 120 * MIN, now - 3 * MIN, 1010.5);
    const calAt = minute(now - 55 * MIN) + 10_000;

    // 출근 보정: 폰 1010.00, 기상청 1012.0 → 보정값 -2.0
    const calibrated = await ok(
      worker,
      `/attendances/${attendance.id}/barometer`,
      'PUT',
      {
        available: true,
        hpa: 1010.0,
        samples: 25,
        spreadHpa: 0.04,
        capturedAt: new Date(calAt).toISOString(),
      },
    );
    assert.equal(calibrated.calibration.status, 'ok');
    assert.equal(calibrated.calibration.offsetHpa, -2);
    assert.equal(calibrated.calibration.station.stn, 901);
    // EUC-KR 지점 이름을 깨지지 않게 읽는다.
    assert.equal(calibrated.calibration.station.name, '가지점');
    assert.equal(calibrated.calibration.atSite, true);
    const stations = (
      await db.query(
        'select stations from site_weather_stations where site_id=$1',
        [siteId],
      )
    ).rows[0].stations;
    assert.deepEqual(
      stations.map((s) => s.stn),
      [901, 903],
    );

    // 흔들린 값과 기압계 없음은 그대로 남기되 보정으로 쓰지 않는다.
    const shaky = await ok(
      worker,
      `/attendances/${attendance.id}/barometer`,
      'PUT',
      {
        available: true,
        hpa: 1010.2,
        samples: 25,
        spreadHpa: 0.6,
        capturedAt: new Date(now - 54 * MIN).toISOString(),
      },
    );
    assert.equal(shaky.calibration.status, 'rejected');
    assert.equal(shaky.calibration.reason, 'unstable');
    // 남의 출근에는 보낼 수 없다.
    assert.equal(
      (
        await req(stranger, `/attendances/${attendance.id}/barometer`, 'PUT', {
          available: false,
        })
      ).status,
      404,
    );

    // 사고: 기상청 1011.0(날씨로 1hPa 내려감), 폰 1005.4 → 출근한 곳보다 약 30m 위
    const incidentId = randomUUID();
    await db.query(
      "insert into incidents(id,worker_id,site_id,attendance_id,foreman_id,zone,source,status,created_at) values ($1,$2,$3,$4,$5,'A동 2층','abnormal_movement','awaiting_worker',$6)",
      [
        incidentId,
        worker.id,
        siteId,
        attendance.id,
        foreman.id,
        new Date(now - MIN),
      ],
    );
    assert.equal(
      (
        await req(stranger, `/incidents/${incidentId}/pressure`, 'PUT', {
          hpa: 1005.4,
          samples: 12,
          spreadHpa: 0.05,
          capturedAt: new Date(now - MIN).toISOString(),
        })
      ).status,
      404,
    );
    const first = await ok(worker, `/incidents/${incidentId}/pressure`, 'PUT', {
      hpa: 1005.4,
      samples: 12,
      spreadHpa: 0.05,
      capturedAt: new Date(now - MIN).toISOString(),
    });
    assert.equal(first.height.basis, 'check_in');
    assert.ok(
      Math.abs(first.height.centerM - 30.15) < 0.15,
      JSON.stringify(first.height),
    );
    // 사고 분의 값은 아직 발표 전 → 최근 값으로 먼저 내고 표시
    assert.equal(first.height.refined, false);
    assert.ok(first.height.reference.lagSeconds >= 60);
    assert.equal(first.height.reference.stn, 901);
    assert.ok(first.height.fromM < 30 && first.height.toM > 30);
    assert.ok(['ok', 'low_accuracy'].includes(first.height.status));
    // 같은 값을 다시 보내면(미래 시각을 당겨 저장해 시각이 조금 달라도) 한 줄만 둔다
    await ok(worker, `/incidents/${incidentId}/pressure`, 'PUT', {
      hpa: 1005.4,
      samples: 12,
      spreadHpa: 0.05,
      capturedAt: new Date(now).toISOString(),
    });
    assert.deepEqual(
      (
        await db.query(
          'select hpa from incident_pressures where incident_id=$1',
          [incidentId],
        )
      ).rows.map((r) => r.hpa),
      [1005.4],
    );

    // 볼 수 있는 사람: 당사자·반장. 다른 사람은 404
    await ok(foreman, `/incidents/${incidentId}/height`);
    assert.equal(
      (await req(stranger, `/incidents/${incidentId}/height`)).status,
      404,
    );

    // 발표가 들어오면 정확한 분의 값으로 새 추정을 더한다(앞 추정은 남김).
    fill(901, now - 3 * MIN, now + MIN, 1011.0);
    weather.client.minuteCache.clear();
    await weather.processPending();
    const refined = (await ok(worker, `/incidents/${incidentId}/height`))
      .height;
    assert.equal(refined.refined, true);
    assert.equal(refined.history.length, 1);
    assert.equal(refined.history[0].refined, false);
    assert.ok(Math.abs(refined.centerM - 30.15) < 0.15);

    // 발표 대기 보정: 지금 분은 아직 없음 → 대기 → 발표 뒤 채움
    const pendingAttendance = (
      await db.query(
        "insert into attendances(user_id,site_id,work_date,checked_in_at,zone,location_status) values($1,$2,$3,$4,'A동 2층','unverified') returning id",
        [foreman.id, siteId, workDate, new Date(now - 5 * MIN)],
      )
    ).rows[0];
    // 지금 분과 다음 분은 아직 발표 전으로 되돌린다.
    series.get(901).delete(minute(now));
    series.get(901).delete(minute(now + MIN));
    weather.client.minuteCache.clear();
    const waiting = await ok(
      foreman,
      `/attendances/${pendingAttendance.id}/barometer`,
      'PUT',
      {
        available: true,
        hpa: 1009.0,
        samples: 10,
        spreadHpa: 0.02,
        capturedAt: new Date(now).toISOString(),
      },
    );
    assert.equal(waiting.calibration.status, 'pending_reference');
    assert.equal(waiting.calibration.atSite, false);
    fill(901, now - 3 * MIN, now + MIN, 1011.0);
    weather.client.minuteCache.clear();
    await weather.processPending();
    const filled = (
      await db.query(
        'select status, offset_hpa from barometer_calibrations where id=$1',
        [waiting.calibration.id],
      )
    ).rows[0];
    assert.equal(filled.status, 'ok');
    assert.ok(Math.abs(filled.offset_hpa + 2) < 1e-9);

    // 응답 없음 사건에 새 충격이 오면 사건은 이어진다. 새 충격의 기압은 덧붙이고 추정은 가장 늦은 값으로 한다.
    const repeatId = randomUUID();
    await db.query(
      "update incidents set status='closed', closed_at=now() where id=$1",
      [incidentId],
    );
    await db.query(
      "insert into incidents(id,worker_id,site_id,attendance_id,foreman_id,zone,source,status,created_at) values ($1,$2,$3,$4,$5,'A동 2층','abnormal_movement','awaiting_worker',$6)",
      [
        repeatId,
        worker.id,
        siteId,
        attendance.id,
        foreman.id,
        new Date(now - 30 * MIN),
      ],
    );
    // 처음 충격: 1008.0 → 출근한 곳(1009.0)보다 약 8.4m 위
    const before = await ok(worker, `/incidents/${repeatId}/pressure`, 'PUT', {
      hpa: 1008.0,
      samples: 12,
      spreadHpa: 0.05,
      capturedAt: new Date(now - 30 * MIN).toISOString(),
    });
    assert.ok(
      Math.abs(before.height.centerM - 8.36) < 0.15,
      JSON.stringify(before.height),
    );
    // 새 충격: 1005.4 → 약 30m 위
    const after = await ok(worker, `/incidents/${repeatId}/pressure`, 'PUT', {
      hpa: 1005.4,
      samples: 12,
      spreadHpa: 0.05,
      capturedAt: new Date(now - MIN).toISOString(),
    });
    assert.ok(
      Math.abs(after.height.centerM - 30.15) < 0.15,
      JSON.stringify(after.height),
    );
    assert.ok(
      after.height.history.some((h) => Math.abs(h.centerM - 8.36) < 0.15),
    );
    assert.deepEqual(
      (
        await db.query(
          'select hpa from incident_pressures where incident_id=$1 order by captured_at',
          [repeatId],
        )
      ).rows.map((r) => r.hpa),
      [1008, 1005.4],
    );
    // 2분 안에 다시 넘어져도 값이 다르면 새 충격이다. 높이는 새 값으로 바뀐다.
    const again = await ok(worker, `/incidents/${repeatId}/pressure`, 'PUT', {
      hpa: 1008,
      samples: 12,
      spreadHpa: 0.05,
      capturedAt: new Date(now - 30_000).toISOString(),
    });
    assert.ok(again.height.centerM < 20, JSON.stringify(again.height));
    assert.equal(
      (
        await db.query(
          'select count(*)::int n from incident_pressures where incident_id=$1',
          [repeatId],
        )
      ).rows[0].n,
      3,
    );

    // 현장 좌표가 없으면 관측소를 고를 수 없다. 기다려도 바뀌지 않으니 발표 대기가 아니라 기준 없음으로 둔다.
    await db.query(
      'insert into sites(id,name,code,foreman_user_id) values($1,$2,$3,$4)',
      [
        bareSiteId,
        '좌표 없는 현장',
        'W' + bareSiteId.slice(0, 7).toUpperCase(),
        foreman.id,
      ],
    );
    const bareAttendance = (
      await db.query(
        "insert into attendances(user_id,site_id,work_date,checked_in_at,zone,location_status) values($1,$2,$3,$4,'A동 2층','unverified') returning id",
        [stranger.id, bareSiteId, workDate, new Date(now - 5 * MIN)],
      )
    ).rows[0];
    const bare = await ok(
      stranger,
      `/attendances/${bareAttendance.id}/barometer`,
      'PUT',
      {
        available: true,
        hpa: 1009.0,
        samples: 10,
        spreadHpa: 0.02,
        capturedAt: new Date(now).toISOString(),
      },
    );
    assert.equal(bare.calibration.status, 'no_reference');
    assert.equal(bare.calibration.reason, 'no_station');

    // 시험용 기준 기압 조회: 현장 구성원만
    const from = new Date(now - 30 * MIN).toISOString();
    const to = new Date(now).toISOString();
    const series1 = await ok(
      worker,
      `/sites/${siteId}/weather/pressure?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`,
    );
    assert.equal(series1.station.stn, 901);
    assert.ok(series1.readings.length >= 25);
    assert.ok(series1.readings.every((r) => r.pa === 1011 && r.valid));
    assert.equal(
      (
        await req(
          stranger,
          `/sites/${siteId}/weather/pressure?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`,
        )
      ).status,
      403,
    );

    // 기상청으로는 관측소 번호·시각·형식·키만 나간다. 위치·기압은 보내지 않는다.
    const allowed = new Set([
      'authKey,disp,help,stn,tm1,tm2',
      'authKey,help,inf',
    ]);
    for (const [, keys] of asked) assert.ok(allowed.has(keys), keys);
  },
);
