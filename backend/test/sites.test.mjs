import 'reflect-metadata';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { NestFactory } from '@nestjs/core';
import { drizzle } from 'drizzle-orm/node-postgres';
import { migrate } from 'drizzle-orm/node-postgres/migrator';
import { Pool } from 'pg';
import { AppModule } from '../dist/app.module.js';
import { AuthService } from '../dist/auth/auth.service.js';
import { readableSiteCode } from '../dist/sites/sites.service.js';

const testDatabaseUrl = process.env.TEST_DATABASE_URL;

test(
  '현장 확인·참여 PostgreSQL 통합 검사',
  {
    skip: testDatabaseUrl ? false : 'TEST_DATABASE_URL 지정 시 실행',
    timeout: 120_000,
  },
  async (t) => {
    const dbName = decodeURIComponent(
      new URL(testDatabaseUrl).pathname.slice(1),
    );
    assert.ok(dbName.endsWith('_test'), '이름이 _test로 끝나는 별도 DB만 사용');
    const db = new Pool({
      connectionString: testDatabaseUrl,
      connectionTimeoutMillis: 5000,
    });
    const previousUrl = process.env.DATABASE_URL;
    process.env.DATABASE_URL = testDatabaseUrl;
    const userIds = [];
    const siteIds = [];
    let app;

    t.after(async () => {
      try {
        await app?.close();
        if (siteIds.length) {
          await db.query(
            'DELETE FROM incidents WHERE site_id=ANY($1::uuid[])',
            [siteIds],
          );
          await db.query(
            'DELETE FROM attendances WHERE site_id=ANY($1::uuid[])',
            [siteIds],
          );
        }
        if (siteIds.length)
          await db.query('DELETE FROM sites WHERE id = ANY($1::uuid[])', [
            siteIds,
          ]);
        if (userIds.length)
          await db.query('DELETE FROM users WHERE id = ANY($1::uuid[])', [
            userIds,
          ]);
      } finally {
        await db.end();
        if (previousUrl === undefined) delete process.env.DATABASE_URL;
        else process.env.DATABASE_URL = previousUrl;
      }
    });

    const connected = await db.query('SELECT current_database() AS name');
    assert.equal(connected.rows[0].name, dbName);
    await migrate(drizzle(db), {
      migrationsFolder: fileURLToPath(new URL('../drizzle', import.meta.url)),
    });
    app = await NestFactory.create(AppModule, { logger: false });
    await app.listen(0, '127.0.0.1');
    const baseUrl = await app.getUrl();
    const auth = app.get(AuthService);
    async function account(name) {
      const email = `${randomUUID()}@example.com`;
      const password = 'sitesTestPassword';
      const { user } = await auth.signup({ name, email, password });
      userIds.push(user.id);
      const { accessToken } = await auth.login({ email, password });
      return { user, token: accessToken };
    }
    const northForeman = await account('첫 번째 현장 반장');
    const southForeman = await account('두 번째 현장 반장');
    const first = await account('첫 번째 검사 작업자');
    const second = await account('두 번째 검사 작업자');
    async function site(name, code, foreman) {
      const { rows } = await db.query(
        'INSERT INTO sites (name, code, foreman_user_id) VALUES ($1, $2, $3) RETURNING id',
        [name, code, foreman.user.id],
      );
      const id = rows[0].id;
      siteIds.push(id);
      return { id, name, foremanName: foreman.user.name };
    }
    const code = `SS-${randomUUID().slice(0, 8).toUpperCase()}`;
    const legacyCode = randomUUID().slice(0, 8).toUpperCase();
    const unknownCode = randomUUID().slice(-12).toUpperCase();
    const north = await site('첫 번째 검사 현장', code, northForeman);
    const south = await site('두 번째 검사 현장', legacyCode, southForeman);
    const lookup = '/sites/lookup';
    const join = `/sites/${north.id}/join`;
    async function request(method, path, body, token) {
      const headers = { 'Content-Type': 'application/json' };
      if (token !== undefined) headers.Authorization = `Bearer ${token}`;
      const response = await fetch(`${baseUrl}${path}`, {
        method,
        headers,
        body: JSON.stringify(body),
        signal: AbortSignal.timeout(10_000),
      });
      assert.equal(response.headers.get('cache-control'), 'no-store');
      return { status: response.status, body: await response.json() };
    }
    const post = (path, body, token) => request('POST', path, body, token);
    const put = (path, body, token) => request('PUT', path, body, token);
    const get = (path, token) => request('GET', path, undefined, token);
    async function members(siteId) {
      const { rows } = await db.query(
        'SELECT user_id FROM site_memberships WHERE site_id = $1 ORDER BY user_id',
        [siteId],
      );
      return rows.map((row) => row.user_id);
    }
    function expectError(result, status, errorCode) {
      assert.equal(result.status, status);
      assert.equal(result.body.error.code, errorCode);
      assert.equal(typeof result.body.error.message, 'string');
    }

    await t.test(
      '조회는 현장 ID·이름·반장 이름만 공개하고 소속을 만들지 않음',
      async () => {
        assert.deepEqual(
          await post(lookup, { code: ` ${code.toLowerCase()} ` }, first.token),
          { status: 200, body: { site: north } },
        );
        assert.deepEqual(
          await post(lookup, { code: legacyCode }, first.token),
          { status: 200, body: { site: south } },
        );
        // 새 코드는 4-4 여덟 자이고, 하이픈 없이 쳐도 찾는다.
        const readable = readableSiteCode();
        assert.match(readable, /^[2-9A-HJKMNP-Z]{4}-[2-9A-HJKMNP-Z]{4}$/);
        const east = await site('세 번째 검사 현장', readable, southForeman);
        assert.equal(
          (
            await post(
              lookup,
              { code: readable.replace('-', '').toLowerCase() },
              first.token,
            )
          ).body.site.id,
          east.id,
        );
        assert.deepEqual(await members(north.id), []);
        assert.deepEqual(await members(south.id), []);
      },
    );

    await t.test(
      '인증·입력·코드와 현장 일치 확인에 실패하면 소속이 생기지 않음',
      async () => {
        for (const path of [lookup, join]) {
          for (const token of [undefined, 'invalid']) {
            expectError(await post(path, { code }, token), 401, 'UNAUTHORIZED');
          }
          for (const body of [
            {},
            { code: '  ' },
            { code: '한글' },
            { code: 'A'.repeat(13) },
            { code, role: 'foreman' },
            { code, userId: second.user.id },
          ]) {
            expectError(
              await post(path, body, first.token),
              400,
              'VALIDATION_ERROR',
            );
          }
          expectError(
            await post(path, { code: unknownCode }, first.token),
            404,
            'SITE_NOT_FOUND',
          );
        }
        expectError(
          await post(join, { code: legacyCode }, first.token),
          404,
          'SITE_NOT_FOUND',
        );
        expectError(
          await post('/sites/invalid/join', { code }, first.token),
          404,
          'SITE_NOT_FOUND',
        );
        assert.deepEqual(await members(north.id), []);
        assert.deepEqual(await members(south.id), []);
      },
    );

    await t.test(
      '같은 사람의 동시 요청과 재전송은 소속 한 건만 저장',
      async () => {
        const responses = await Promise.all(
          Array.from({ length: 4 }, () =>
            post(join, { code: code.toLowerCase() }, first.token),
          ),
        );
        assert.deepEqual(
          responses.map((r) => r.status).sort(),
          [200, 200, 200, 201],
        );
        for (const response of responses)
          assert.deepEqual(response.body, { site: north });
        assert.deepEqual(await post(join, { code }, first.token), {
          status: 200,
          body: { site: north },
        });
        assert.deepEqual(await members(north.id), [first.user.id]);
        assert.deepEqual(await members(south.id), []);
      },
    );

    await t.test(
      '다른 작업자의 참여는 로그인한 본인의 소속만 추가',
      async () => {
        assert.deepEqual(await post(join, { code }, second.token), {
          status: 201,
          body: { site: north },
        });
        assert.deepEqual(
          await members(north.id),
          [first.user.id, second.user.id].sort(),
        );
        assert.deepEqual(await members(south.id), []);
      },
    );

    await t.test(
      '현장 생성 응답 유실과 동시 재전송은 같은 현장·코드 반환',
      async () => {
        const body = { name: '재전송 현장', requestId: randomUUID() };
        const results = await Promise.all([
          post('/sites', body, southForeman.token),
          post('/sites', body, southForeman.token),
        ]);
        assert.deepEqual(results[0], results[1]);
        assert.equal(results[0].status, 201);
        const id = results[0].body.site.id;
        siteIds.push(id);
        assert.equal(
          (
            await put(
              '/sites/' + id + '/settings',
              { name: '수정 후' },
              southForeman.token,
            )
          ).status,
          200,
        );
        assert.equal(
          (await post('/sites', body, southForeman.token)).body.site.id,
          id,
        );
        assert.equal(
          (
            await post(
              '/sites',
              { ...body, name: '다른 요청' },
              southForeman.token,
            )
          ).status,
          409,
        );
        for (let i = 0; i < 63; i++) {
          const token = i % 2 ? first.token : second.token;
          assert.equal((await get('/auth/me', token)).status, 200);
          assert.equal((await get('/sites/mine', token)).status, 200);
        }
      },
    );
    await t.test(
      '휴식·교대 변경은 아직 발송하지 않은 예약에만 반영',
      async () => {
        const created = await post(
          '/sites',
          { name: '예약 검사' },
          southForeman.token,
        );
        const id = created.body.site.id;
        siteIds.push(id);
        const shift = (
          await db.query(
            "insert into attendances(site_id,user_id,work_date,checked_in_at) values ($1,$2,(now() at time zone 'Asia/Seoul')::date+1,now()) returning id",
            [id, southForeman.user.id],
          )
        ).rows[0].id;
        const edit = async (breakReturnTime, shiftChangeTime) =>
          assert.equal(
            (
              await put(
                '/sites/' + id + '/settings',
                { name: '예약 검사', breakReturnTime, shiftChangeTime },
                southForeman.token,
              )
            ).status,
            200,
          );
        const rows = async () =>
          (
            await db.query(
              "select p.id,kind,to_char(due_at at time zone 'Asia/Seoul','HH24:MI') as at from work_prompts p where attendance_id=$1 order by kind",
              [shift],
            )
          ).rows;
        await edit('09:00', '12:00');
        const [rest, change] = await rows();
        await db.query(
          "update site_notices set status='sent',attempts=1 where entity_id=$1",
          [change.id],
        );
        await edit('10:30', '14:00');
        const [newRest, sent] = await rows();
        assert.equal(newRest.at, '10:30');
        assert.equal(sent.id, change.id);
        assert.equal(sent.at, '12:00');
        assert.equal(
          (
            await db.query('select id from site_notices where entity_id=$1', [
              rest.id,
            ])
          ).rowCount,
          0,
        );
        await edit(null, '14:00');
        assert.deepEqual(await rows(), [sent]);
      },
    );

    const sitePath = `/sites/${north.id}`;
    const profile = { occupation: '철근', zone: '2층', expectedWage: 150000 };
    let firstShift;
    let secondShift;
    await t.test(
      '현장 생성·소속 조회, 직종과 구역 설정, GPS 권한 거절 시에도 출근 저장',
      async () => {
        const created = await post(
          '/sites',
          { name: '별도 검사 현장' },
          southForeman.token,
        );
        assert.equal(created.status, 201);
        siteIds.push(created.body.site.id);
        const settings = {
          name: north.name,
          center: { latitude: 37.53, longitude: 127.02 },
          foremanPhone: '02-0000-0000',
          breakReturnTime: '12:00',
          shiftChangeTime: '18:00',
        };
        assert.equal(
          (await put(sitePath + '/settings', settings, second.token)).status,
          403,
        );
        assert.equal(
          (await put(sitePath + '/settings', settings, northForeman.token))
            .status,
          200,
        );
        const configured = (await get('/sites/mine', first.token)).body
          .sites[0];
        assert.equal(configured.foremanPhone, settings.foremanPhone);
        assert.deepEqual(configured.center, settings.center);
        const createdSites = (await get('/sites/mine', southForeman.token)).body
          .sites;
        assert.equal(
          createdSites.find((site) => site.id === created.body.site.id).center,
          null,
        );
        assert.equal(
          (await post('/attendances', { siteId: north.id }, southForeman.token))
            .status,
          403,
        );
        assert.equal(
          (await post('/attendances', { siteId: north.id }, first.token))
            .status,
          409,
        );
        assert.equal(
          (await put(sitePath + '/profile', profile, first.token)).status,
          200,
        );
        assert.equal(
          (
            await put(
              sitePath + '/profile',
              { ...profile, expectedWage: null },
              second.token,
            )
          ).status,
          200,
        );
        const fix = {
          ...settings.center,
          accuracyMeters: 10,
          capturedAt: new Date().toISOString(),
        };
        for (const [location, expected] of [
          [fix, 'inside'],
          [{ ...fix, latitude: 37.5327, accuracyMeters: 80 }, 'unverified'],
          [{ ...fix, latitude: 37.6 }, 'outside'],
          [{ ...fix, accuracyMeters: 999 }, 'unverified'],
          [{ ...fix, capturedAt: '2000-01-01T00:00:00Z' }, 'unverified'],
        ]) {
          assert.deepEqual(
            (
              await post(
                sitePath + '/check-location',
                { location },
                first.token,
              )
            ).body,
            { locationStatus: expected },
          );
        }
        const saved = await post(
          '/attendances',
          { siteId: north.id, location: null },
          first.token,
        );
        assert.equal(saved.status, 201);
        firstShift = saved.body.attendance;
        assert.equal(firstShift.locationStatus, 'unverified');
        assert.equal(firstShift.buddyUserId, northForeman.user.id);
        // 반장이 동료면 근무와 관계없이 반장으로 호출된다.
        assert.equal(
          (await get(`/attendances/${firstShift.id}/context`, first.token)).body
            .buddy.callable,
          true,
        );
        assert.equal(firstShift.expectedWage, profile.expectedWage);
        secondShift = (
          await post(
            '/attendances',
            { siteId: north.id, location: fix },
            second.token,
          )
        ).body.attendance;
        assert.equal(secondShift.locationStatus, 'inside');
        assert.equal(secondShift.buddyUserId, first.user.id);
        // 짝이 반장에서 새로 출근한 동료로 바뀐 사람에게만 알린다. 막 출근한 사람은 화면에서 본다.
        const buddyNotices = async (shiftId) =>
          (
            await db.query(
              "SELECT count(*)::int AS n FROM site_notices WHERE kind='buddy_changed' AND entity_id=$1",
              [shiftId],
            )
          ).rows[0].n;
        assert.equal(await buddyNotices(firstShift.id), 1);
        assert.equal(await buddyNotices(secondShift.id), 0);
        assert.equal(
          (await get('/attendances/today', first.token)).body.attendance
            .buddyUserId,
          second.user.id,
        );
        const context = (
          await get(`/attendances/${firstShift.id}/context`, first.token)
        ).body;
        assert.equal(context.buddy.name, second.user.name);
        assert.equal(context.buddy.attendanceId, secondShift.id);
        assert.equal(context.buddy.checkedOutAt, null);
        assert.equal(context.buddy.zone, profile.zone);
        assert.equal(context.buddy.callable, true);
        // 짝이 먼저 퇴근했으면(반장이 먼저 퇴근한 경우처럼 짝이 바뀌지 않을 때) 퇴근 시각을 알린다.
        await db.query(
          'UPDATE attendances SET checked_out_at=now() WHERE id=$1',
          [secondShift.id],
        );
        const leftBuddy = (
          await get(`/attendances/${firstShift.id}/context`, first.token)
        ).body.buddy;
        assert.ok(leftBuddy.checkedOutAt);
        assert.equal(leftBuddy.device, null);
        await db.query(
          'UPDATE attendances SET checked_out_at=NULL WHERE id=$1',
          [secondShift.id],
        );
        // 퇴근을 누르지 않은 채 출근 24시간이 지난 동료는 호출되지 않는다고 알린다.
        const moveCheckIn = (hours) =>
          db.query(
            'UPDATE attendances SET checked_in_at=checked_in_at+make_interval(hours => $2) WHERE id=$1',
            [secondShift.id, hours],
          );
        await moveCheckIn(-25);
        assert.equal(
          (await get(`/attendances/${firstShift.id}/context`, first.token)).body
            .buddy.callable,
          false,
        );
        await moveCheckIn(25);
        assert.deepEqual(context.device, {
          state: 'unverified',
          lastSeenAt: null,
        });
        const devicePath = `/attendances/${firstShift.id}/device-status`;
        const deviceInput = {
          state: 'not_carried',
          observedAt: new Date().toISOString(),
        };
        assert.equal(
          (await put(devicePath, deviceInput, second.token)).status,
          404,
        );
        assert.equal(
          (await put(devicePath, { ...deviceInput, latitude: 37 }, first.token))
            .status,
          400,
        );
        const report = await put(devicePath, deviceInput, first.token);
        assert.equal(report.status, 200);
        assert.equal(report.body.device.state, 'not_carried');
        assert.ok(report.body.device.lastSeenAt);
        assert.deepEqual(
          await put(devicePath, deviceInput, first.token),
          report,
        );
        const peerDevice = async () =>
          (await get(`/attendances/${secondShift.id}/context`, second.token))
            .body.buddy.device;
        assert.deepEqual(await peerDevice(), report.body.device);
        // 30초마다 오던 휴대 상태가 2분 넘게 끊기면(앱이 강제로 꺼짐 등) 동료 화면에 '휴대 중'으로 두지 않는다.
        await db.query(
          "UPDATE shift_devices SET observed_at=now()-interval '3 minutes', received_at=now()-interval '3 minutes' WHERE attendance_id=$1",
          [firstShift.id],
        );
        assert.equal((await peerDevice()).state, 'unverified');
        await db.query(
          "UPDATE shift_devices SET observed_at=now()-interval '6 minutes', received_at=now()-interval '6 minutes' WHERE attendance_id=$1",
          [firstShift.id],
        );
        assert.equal((await peerDevice()).state, 'unverified');
        assert.equal(
          (
            await db.query(
              'SELECT count(*)::int AS n FROM incidents WHERE worker_id=$1',
              [first.user.id],
            )
          ).rows[0].n,
          0,
        );
        assert.equal(
          (await get(sitePath + '/workers', southForeman.token)).status,
          403,
        );
        assert.equal(
          JSON.stringify(
            (await get(sitePath + '/workers', northForeman.token)).body,
          ).includes('latitude'),
          false,
        );
        // 실시간 위치 도면: 그 현장 반장만, 출근 중인 사람만, 받은 지 5분 안의 위치만 준다.
        const livePath = sitePath + '/live-locations';
        assert.equal((await get(livePath, southForeman.token)).status, 403);
        assert.equal((await get(livePath, first.token)).status, 403);
        await db.query(
          `UPDATE shift_devices SET state='carried', observed_at=now(), received_at=now(),
           location=jsonb_build_object('latitude',37.5,'longitude',127.03,'accuracyMeters',12,'capturedAt',now()::text)
           WHERE attendance_id=$1`,
          [firstShift.id],
        );
        const live = await get(livePath, northForeman.token);
        assert.equal(live.status, 200);
        assert.ok(Date.parse(live.body.now));
        const mine = live.body.workers.find((w) => w.userId === first.user.id);
        assert.equal(mine.device.state, 'carried');
        assert.deepEqual(
          [
            mine.location.latitude,
            mine.location.longitude,
            mine.location.accuracyM,
          ],
          [37.5, 127.03, 12],
        );
        assert.equal(mine.call, null);
        assert.equal(
          live.body.workers.some((w) => w.userId === northForeman.user.id),
          false,
        );
        await db.query(
          "UPDATE shift_devices SET received_at=now()-interval '6 minutes' WHERE attendance_id=$1",
          [firstShift.id],
        );
        const stale = (
          await get(livePath, northForeman.token)
        ).body.workers.find((w) => w.userId === first.user.id);
        assert.equal(stale.location, null);
        assert.ok(stale.device);
      },
    );

    await t.test(
      '모름 재전송은 반장 요청 하나, 정정 전 답변은 이력에 남고 다른 현장에는 비공개',
      async () => {
        const path = `/attendances/${firstShift.id}/safety-check`;
        const input = {
          fallHazard: 'unknown',
          floorAndGuardrail: 'confirmed',
          protectiveEquipment: 'confirmed',
        };
        assert.equal((await put(path, input, first.token)).status, 200);
        assert.equal((await put(path, input, first.token)).status, 200);
        assert.equal(
          (await get(sitePath + '/safety-requests', southForeman.token)).status,
          403,
        );
        const pending = await get(
          sitePath + '/safety-requests',
          northForeman.token,
        );
        assert.equal(pending.body.requests.length, 1);
        assert.equal(pending.body.requests[0].fallHazard, 'unknown');
        const ack =
          sitePath + `/safety-requests/${firstShift.id}/acknowledgement`;
        const expected = {
          expectedRequestedAt: pending.body.requests[0].requestedAt,
        };
        assert.equal((await put(ack, {}, northForeman.token)).status, 400);
        const changed = {
          ...input,
          fallHazard: 'confirmed',
          protectiveEquipment: 'unknown',
        };
        assert.equal((await put(path, changed, first.token)).status, 200);
        assert.equal(
          (await put(ack, expected, northForeman.token)).status,
          409,
        );
        const revised = (
          await get(sitePath + '/safety-requests', northForeman.token)
        ).body.requests[0];
        assert.equal(revised.acknowledgedAt, null);
        expected.expectedRequestedAt = revised.requestedAt;
        const firstAck = await put(ack, expected, northForeman.token);
        assert.equal(firstAck.status, 200);
        assert.deepEqual(
          await put(ack, expected, northForeman.token),
          firstAck,
        );
        assert.equal(
          (await put(path, { ...input, fallHazard: 'confirmed' }, first.token))
            .status,
          200,
        );
        assert.equal(
          (await get(sitePath + '/safety-requests', northForeman.token)).body
            .requests.length,
          0,
        );
        const events = await db.query(
          "SELECT type,details->>'fallHazard' AS answer FROM audit_events WHERE entity_id=$1 AND type IN ('safety_check.saved','safety_check.corrected') ORDER BY seq",
          [firstShift.id],
        );
        assert.deepEqual(
          events.rows.map((r) => r.answer),
          ['unknown', 'confirmed', 'confirmed'],
        );
        assert.equal(
          (
            await db.query(
              "SELECT COUNT(*)::int AS n FROM site_notices WHERE entity_id=$1 AND kind='safety_review'",
              [firstShift.id],
            )
          ).rows[0].n,
          2,
        );
      },
    );

    await t.test(
      '교차 확인은 동료 양방향·불일치 재확인·사진 선택을 구분하고 고위험 상태를 공유',
      async () => {
        const peer = `/attendances/${firstShift.id}/peer-check`;
        assert.equal(
          (await put(peer, { outcome: 'checked' }, first.token)).status,
          404,
        );
        assert.equal(
          (
            await put(
              peer,
              { outcome: 'mismatch', photoId: randomUUID() },
              second.token,
            )
          ).status,
          400,
        );
        assert.equal(
          (await put(peer, { outcome: 'mismatch' }, second.token)).status,
          200,
        );
        const status = async () =>
          (
            await get(sitePath + '/workers', northForeman.token)
          ).body.workers.find((r) => r.userId === first.user.id).peerStatus;
        assert.equal(await status(), 'mismatch');
        assert.equal(
          (await put(peer, { outcome: 'checked' }, second.token)).status,
          200,
        );
        assert.equal(await status(), 'pending');
        assert.equal(
          (
            await put(
              `/attendances/${secondShift.id}/peer-check`,
              { outcome: 'checked' },
              first.token,
            )
          ).status,
          200,
        );
        assert.equal(await status(), 'statement_only');
        const photos = await Promise.all(
          [first, second].map(async (person) => {
            const { rows } = await db.query(
              "INSERT INTO photos(site_id,owner_id,purpose,bytes) VALUES ($1,$2,'ppe',$3) RETURNING id",
              [north.id, person.user.id, Buffer.from('test bytes')],
            );
            return rows[0].id;
          }),
        );
        assert.equal(
          (
            await put(
              peer,
              { outcome: 'checked', photoId: photos[0] },
              second.token,
            )
          ).status,
          404,
        );
        assert.equal(
          (
            await put(
              peer,
              { outcome: 'checked', photoId: photos[1] },
              second.token,
            )
          ).status,
          200,
        );
        assert.equal(await status(), 'statement_only');
        assert.equal(
          (
            await put(
              `/attendances/${secondShift.id}/peer-check`,
              { outcome: 'checked', photoId: photos[0] },
              first.token,
            )
          ).status,
          200,
        );
        assert.equal(await status(), 'photo_confirmed');
        const risk = `/attendances/${firstShift.id}/high-risk`;
        const started = await put(risk, { task: 'scaffold' }, first.token);
        assert.equal(started.status, 200);
        assert.ok(started.body.highRiskStartedAt);
        assert.deepEqual(
          await put(risk, { task: 'scaffold' }, first.token),
          started,
        );
        assert.equal(
          (await get(`/attendances/${secondShift.id}/context`, second.token))
            .body.buddy.highRiskTask,
          'scaffold',
        );
        assert.equal(
          (await put(risk, { task: null }, first.token)).body.highRiskTask,
          null,
        );
        await put(risk, { task: 'ladder' }, first.token);
        await put(risk, { task: null }, first.token);
        // 시작·끝 버튼을 직접 누른 사람에게 그 자리에서 "안전하신가요?"를 다시 묻지 않는다.
        const contextPrompts = async () =>
          (await get(`/attendances/${firstShift.id}/context`, first.token)).body
            .prompts;
        assert.deepEqual(
          (await contextPrompts()).filter((p) =>
            p.kind.startsWith('high_risk'),
          ),
          [],
        );
        // 예전에 만든 시작 확인은 답하기 전에 고위험을 끝냈으면 취소로 둔다.
        const legacy = (
          await db.query(
            `INSERT INTO work_prompts(attendance_id,kind,due_at,expires_at) VALUES
              ($1,'high_risk_start',now()-interval '2 minutes',now()+interval '13 minutes'),
              ($1,'high_risk_end',now()-interval '1 minute',now()+interval '14 minutes') RETURNING id,kind`,
            [firstShift.id],
          )
        ).rows;
        const cancelledStart = (await contextPrompts()).find(
          (p) => p.kind === 'high_risk_start',
        );
        assert.equal(cancelledStart.state, 'cancelled');
        assert.equal(
          (
            await put(
              `/attendances/${firstShift.id}/check-ins/${cancelledStart.id}`,
              { response: 'okay' },
              first.token,
            )
          ).status,
          409,
        );
        await db.query('DELETE FROM work_prompts WHERE id = ANY($1::uuid[])', [
          legacy.map((p) => p.id),
        ]);
        const assign = sitePath + '/buddy-assignment';
        assert.equal(
          (
            await put(
              assign,
              { workerId: first.user.id, buddyId: northForeman.user.id },
              second.token,
            )
          ).status,
          403,
        );
        assert.equal(
          (
            await put(
              assign,
              { workerId: first.user.id, buddyId: northForeman.user.id },
              northForeman.token,
            )
          ).status,
          200,
        );
        assert.equal(
          (await get('/attendances/today', second.token)).body.attendance
            .buddyUserId,
          northForeman.user.id,
        );
        // 반장이 짝을 바꾸면 짝을 잃은 사람과 새 짝을 받은 사람 모두 알림을 받는다.
        const buddyNotices = async (shiftId) =>
          (
            await db.query(
              "SELECT count(*)::int AS n FROM site_notices WHERE kind='buddy_changed' AND entity_id=$1",
              [shiftId],
            )
          ).rows[0].n;
        assert.equal(await buddyNotices(secondShift.id), 1);
        assert.equal(await buddyNotices(firstShift.id), 2);
      },
    );

    await t.test(
      '예약 확인의 무응답은 안전 미확인, 도움 응답은 실제 사건 하나를 생성하고 퇴근 후 재전송도 안전',
      async () => {
        const [due, expired] = await Promise.all(
          ['break_return', 'shift_change'].map(async (kind, index) => {
            const { rows } = await db.query(
              `INSERT INTO work_prompts(attendance_id,kind,due_at,expires_at)
          VALUES ($1,$2,now()-interval '5 minutes',now()+$3::int*interval '1 minute')
              ON CONFLICT(attendance_id,kind) WHERE kind IN ('break_return','shift_change') DO UPDATE SET due_at=excluded.due_at,expires_at=excluded.expires_at RETURNING id`,
              [firstShift.id, kind, index === 0 ? 5 : -1],
            );
            return rows[0].id;
          }),
        );
        const context = (
          await get(`/attendances/${firstShift.id}/context`, first.token)
        ).body;
        assert.equal(
          context.prompts.find((p) => p.id === expired).state,
          'unverified',
        );
        const reply = `/attendances/${firstShift.id}/check-ins/${due}`;
        assert.equal(
          (await put(reply, { response: 'help_needed' }, second.token)).status,
          404,
        );
        assert.equal(
          (await put(reply, { response: 'help_needed' }, first.token)).status,
          200,
        );
        assert.equal(
          (await put(reply, { response: 'help_needed' }, first.token)).status,
          200,
        );
        assert.equal(
          (
            await db.query(
              "SELECT count(*)::int AS n FROM incidents WHERE worker_id=$1 AND source='manual_help'",
              [first.user.id],
            )
          ).rows[0].n,
          1,
        );
        const end = `/attendances/${firstShift.id}/checkout`;
        const saved = await put(end, {}, first.token);
        assert.equal(saved.status, 200);
        assert.ok(saved.body.attendance.checkedOutAt);
        assert.equal(
          (
            await db.query(
              'SELECT count(*)::int AS n FROM shift_devices WHERE attendance_id=$1',
              [firstShift.id],
            )
          ).rows[0].n,
          0,
        );
        assert.deepEqual(await put(end, {}, first.token), saved);
        await put(
          sitePath + '/profile',
          { ...profile, zone: '다음 구역', expectedWage: 999 },
          first.token,
        );
        const date = firstShift.workDate;
        const history = await get(
          `/attendances/records?from=${date}&to=${date}`,
          first.token,
        );
        assert.equal(
          history.body.attendances[0].expectedWage,
          profile.expectedWage,
        );
        assert.equal(history.body.attendances[0].zone, profile.zone);
      },
    );
    await t.test(
      '마이그레이션 이전 출근은 본인이 명시한 현장에 기존 시각·점검을 보존해 연결',
      async () => {
        const worker = await account('이전 버전 작업자');
        await post(join, { code }, worker.token);
        await put(
          sitePath + '/profile',
          { occupation: '철근', zone: '별도 구역' },
          worker.token,
        );
        const {
          rows: [old],
        } = await db.query(
          `INSERT INTO attendances
        (user_id,work_date,checked_in_at,fall_hazard,floor_and_guardrail,protective_equipment,safety_check_updated_at)
        VALUES ($1,(now() AT TIME ZONE 'Asia/Seoul')::date,now()-interval '1 hour','unknown','confirmed','confirmed',now()) RETURNING id,checked_in_at`,
          [worker.user.id],
        );
        assert.equal(
          (await post('/attendances', {}, worker.token)).status,
          409,
        );
        const linked = await post(
          '/attendances',
          { siteId: north.id },
          worker.token,
        );
        assert.equal(linked.status, 200);
        assert.equal(linked.body.attendance.id, old.id);
        assert.equal(
          linked.body.attendance.checkedInAt,
          old.checked_in_at.toISOString(),
        );
        assert.equal(linked.body.attendance.locationStatus, 'unverified');
        assert.equal(linked.body.attendance.safetyCheck.fallHazard, 'unknown');
        assert.deepEqual(
          await post('/attendances', { siteId: north.id }, worker.token),
          linked,
        );
        assert.equal(
          (
            await get(sitePath + '/safety-requests', northForeman.token)
          ).body.requests.filter((r) => r.attendanceId === old.id).length,
          1,
        );
      },
    );
  },
);
