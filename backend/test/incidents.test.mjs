import 'reflect-metadata';
import assert from 'node:assert/strict';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { NestFactory } from '@nestjs/core';
import { drizzle } from 'drizzle-orm/node-postgres';
import { migrate } from 'drizzle-orm/node-postgres/migrator';
import { Pool } from 'pg';
import { AppModule } from '../dist/app.module.js';
import { IncidentService } from '../dist/incidents/incident.service.js';
import { IncidentWorker } from '../dist/incidents/incident.worker.js';
import { PushSender } from '../dist/notifications/push-sender.js';
import { pushMessage } from '../dist/notifications/push-message.js';

test('긴급·현장 FCM 모두 계정 확인 뒤 단말에서 표시할 데이터 메시지', () => {
  const tokens = ['local-test-device'];
  const data = {
    siteId: randomUUID(),
    incidentId: randomUUID(),
    eventId: randomUUID(),
    type: 'incident_alert',
  };
  const urgent = pushMessage(tokens, data, 23000);
  assert.deepEqual(urgent, {
    tokens,
    data,
    android: { priority: 'high', ttl: 23000 },
  });
  const site = pushMessage(
    tokens,
    { siteId: data.siteId, eventId: randomUUID(), type: 'site_notice' },
    60000,
  );
  assert.equal(site.notification, undefined);
  assert.equal(site.android.priority, 'high');
});

const url = process.env.TEST_DATABASE_URL;
test(
  '긴급 대응 PostgreSQL API 및 모의 기기 알림',
  { skip: url ? false : 'TEST_DATABASE_URL 지정 시 실행', timeout: 120000 },
  async (t) => {
    const dbName = decodeURIComponent(new URL(url).pathname.slice(1));
    assert.ok(dbName.endsWith('_test'));
    const db = new Pool({
      connectionString: url,
      connectionTimeoutMillis: 5000,
    });
    const previous = process.env.DATABASE_URL;
    process.env.DATABASE_URL = url;
    const ids = [],
      siteId = randomUUID();
    let app;
    t.after(async () => {
      try {
        await app?.close();
        await db.query('DELETE FROM incidents WHERE site_id=$1', [siteId]);
        await db.query('DELETE FROM attendances WHERE site_id=$1', [siteId]);
        await db.query('DELETE FROM sites WHERE id=$1', [siteId]);
        await db.query('DELETE FROM users WHERE id=ANY($1::uuid[])', [ids]);
      } finally {
        await db.end();
        if (previous === undefined) delete process.env.DATABASE_URL;
        else process.env.DATABASE_URL = previous;
      }
    });
    assert.equal(
      (await db.query('select current_database() as db')).rows[0].db,
      dbName,
    );
    await migrate(drizzle(db), {
      migrationsFolder: fileURLToPath(new URL('../drizzle', import.meta.url)),
    });
    let clock = Date.parse('2026-10-30T01:00:00Z');
    t.mock.method(IncidentWorker.prototype, 'onModuleInit', () => {});
    t.mock.method(IncidentService.prototype, 'now', () => new Date(clock));
    const sent = [];
    let mockDelivery = async () => ({ accepted: true, invalidTokens: [] });
    t.mock.method(
      PushSender.prototype,
      'send',
      async (tokens, payload, ttl) => {
        sent.push({ tokens, payload, ttl });
        return mockDelivery(tokens, payload);
      },
    );
    app = await NestFactory.create(AppModule, { logger: false });
    await app.listen(0, '127.0.0.1');
    const base = await app.getUrl(),
      service = app.get(IncidentService);
    async function user(name) {
      const id = randomUUID(),
        token = randomBytes(32).toString('base64url');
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
    const worker = await user('검사 작업자'),
      manager = await user('검사 반장'),
      buddy = await user('검사 동료'),
      zone = await user('검사 다음 동료'),
      other = await user('다른 현장 작업자');
    await db.query(
      'insert into sites(id,name,code,foreman_user_id) values($1,$2,$3,$4)',
      [siteId, '검사 현장', siteId.slice(0, 8).toUpperCase(), manager.id],
    );
    for (const who of [worker, buddy, zone]) {
      await db.query(
        "insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'목공','2층')",
        [siteId, who.id],
      );
      await db.query(
        "insert into attendances(user_id,site_id,work_date,checked_in_at,zone,buddy_user_id) values($1,$2,'2026-10-30',$3,'2층',$4)",
        [who.id, siteId, new Date(clock), who === worker ? buddy.id : null],
      );
    }
    async function req(person, path, method = 'GET', body) {
      const response = await fetch(base + path, {
        method,
        headers: {
          ...(person ? { Authorization: 'Bearer ' + person.token } : {}),
          ...(body ? { 'Content-Type': 'application/json' } : {}),
        },
        body: body && JSON.stringify(body),
        signal: AbortSignal.timeout(15000),
      });
      return { status: response.status, data: await response.json() };
    }
    async function ok(person, path, method = 'GET', body) {
      const { status, data } = await req(person, path, method, body);
      assert.ok(
        status >= 200 && status < 300,
        method + ' ' + path + ' ' + status + ' ' + JSON.stringify(data),
      );
      return data;
    }
    const startBody = () => ({
      siteId,
      requestId: randomUUID(),
      source: 'abnormal_movement',
      peakG: 3.4,
      location: { latitude: 37, longitude: 127, accuracyMeters: 9 },
      sensorWindow: [{ offsetMs: -100, accelerationG: 3.4 }],
    });
    const start = async (input = startBody()) =>
      (await ok(worker, '/incidents', 'POST', input)).incident;
    let caseId;
    const path = (tail) => '/incidents/' + caseId + tail;
    async function confirmAtSite(who) {
      await ok(who, path('/accept'), 'PUT', {});
      await ok(who, path('/arrival'), 'PUT', {});
      await ok(who, path('/observation'), 'PUT', { condition: 'appears_safe' });
      await ok(who, path('/resolution'), 'PUT', { reason: 'no_help_needed' });
    }
    await t.test(
      '인증/현장 범위, 기기 설정을 따로 저장, 독립적인 119 전화 화면 기록 재시도',
      async () => {
        assert.equal(
          (await req(null, '/incidents', 'POST', startBody())).status,
          401,
        );
        assert.equal(
          (await req(other, '/incidents', 'POST', startBody())).status,
          404,
        );
        assert.deepEqual(
          await ok(buddy, '/me/notification-preferences', 'PUT', {
            sitePush: false,
          }),
          { emergencyPush: true, sitePush: false },
        );
        assert.deepEqual(
          await ok(buddy, '/me/notification-preferences', 'PUT', {
            emergencyPush: false,
          }),
          { emergencyPush: false, sitePush: false },
        );
        await ok(buddy, '/me/notification-preferences', 'PUT', {
          emergencyPush: true,
        });
        for (const p of [manager, buddy, zone])
          await ok(p, '/push-devices/' + randomUUID(), 'PUT', {
            fcmToken: 'test-' + p.id,
          });
        const dial = { requestId: randomUUID() },
          route = '/sites/' + siteId + '/dial-intents';
        const first = await ok(worker, route, 'POST', dial);
        assert.deepEqual(first, await ok(worker, route, 'POST', dial));
        assert.ok(!('connected' in first));
        assert.equal((await req(other, route, 'POST', dial)).status, 403);
      },
    );
    await t.test(
      '15초 내 본인 응답은 오탐 종료. 같은 생성 재시도는 같은 기록',
      async () => {
        const input = startBody();
        const [c, replay, concurrentSignal] = await Promise.all([
          start(input),
          start(input),
          start({ ...input, requestId: randomUUID() }),
        ]);
        assert.equal(c.id, replay.id);
        assert.equal(c.id, concurrentSignal.id);
        caseId = c.id;
        assert.equal((await ok(manager, path(''))).incident.location, null);
        assert.equal(
          (await ok(worker, path(''))).incident.location.latitude,
          37,
        );
        clock += 14999;
        assert.equal(
          (await ok(worker, path(''))).incident.status,
          'awaiting_worker',
        );
        assert.equal((await req(buddy, path(''))).status, 404);
        assert.equal(
          (
            await ok(worker, path('/worker-response'), 'PUT', {
              requestId: randomUUID(),
              response: 'okay',
            })
          ).incident.resolution,
          'worker_confirmed_okay',
        );
        assert.equal((await start(input)).id, caseId);
        assert.equal(
          (await req(worker, '/incidents', 'POST', { ...input, peakG: 4 }))
            .status,
          409,
        );
        await service.processDue();
        await service.dispatchPending();
        assert.equal(sent.length, 0);
      },
    );
    await t.test(
      '본인 15초 경과 후 동료·반장 동시 요청, FCM 접수/수신/열람은 독립 증거',
      async () => {
        caseId = (await start()).id;
        clock += 15000;
        await service.processDue();
        const info = (await ok(manager, path(''))).incident;
        assert.equal(info.status, 'calling');
        const late = (
          await ok(worker, path('/worker-response'), 'PUT', {
            requestId: randomUUID(),
            response: 'okay',
          })
        ).incident;
        assert.equal(late.workerResponse, 'okay');
        assert.equal(late.status, 'calling');
        assert.equal(late.closedAt, null);
        assert.deepEqual(
          info.recipients.map((r) => r.userId).sort(),
          [buddy.id, manager.id].sort(),
        );
        assert.equal(
          info.recipients[0].requestedAt,
          info.recipients[1].requestedAt,
        );
        assert.equal(info.sensorWindow, null);
        for (const who of [zone, other]) {
          assert.equal((await req(who, path(''))).status, 404);
          assert.equal((await req(who, path('/accept'), 'PUT')).status, 404);
          assert.deepEqual(
            (await ok(who, '/incidents/active?siteId=' + siteId)).incidents,
            [],
          );
        }
        const timeline = '/sites/' + siteId + '/timeline';
        const audit = (
          await ok(manager, timeline + '?scope=site')
        ).events.filter((e) => e.entityId === caseId);
        assert.ok(audit.some((e) => e.type === 'incident.signal_detected'));
        assert.equal(
          audit.filter((e) => e.type === 'incident.worker_unanswered').length,
          1,
        );
        assert.ok(!audit.some((e) => e.type === 'incident.response_delayed'));
        assert.doesNotMatch(
          JSON.stringify(audit),
          /latitude|longitude|accuracyMeters|sensorWindow|fcmToken|@example\.com|검사 작업자/,
        );
        assert.ok(
          !(await ok(zone, timeline)).events.some((e) => e.entityId === caseId),
        );
        assert.equal((await req(other, timeline)).status, 403);
        await service.dispatchPending();
        const after = (await ok(buddy, path(''))).incident;
        assert.equal(after.location.accuracyMeters, 9);
        const r = after.recipients.find((x) => x.userId === buddy.id);
        assert.ok(r.sentAt);
        assert.equal(r.receivedAt, null);
        assert.equal(r.openedAt, null);
        const initialAlerts = sent.filter(
          (job) => job.payload.type === 'incident_alert',
        );
        assert.equal(initialAlerts.length, 2);
        for (const job of initialAlerts) {
          assert.equal(job.ttl, 30000);
          assert.deepEqual(job.payload, {
            eventId: job.payload.eventId,
            recipientId: job.tokens.includes('test-' + buddy.id)
              ? buddy.id
              : manager.id,
            siteId,
            incidentId: caseId,
            type: 'incident_alert',
          });
          assert.match(job.payload.eventId, /^[a-f0-9-]{36}$/);
        }
        await ok(buddy, path('/receipt'), 'PUT', { stage: 'received' });
        const opened = (
          await ok(buddy, path('/receipt'), 'PUT', { stage: 'opened' })
        ).incident;
        assert.ok(
          opened.recipients.find((x) => x.userId === buddy.id).openedAt,
        );
        assert.equal(
          (await req(other, path('/receipt'), 'PUT', { stage: 'received' }))
            .status,
          404,
        );
        assert.equal((await req(zone, path(''))).status, 404);
        clock += 29999;
        await service.processDue();
        assert.equal((await req(zone, path(''))).status, 404);
        clock += 1;
        await service.processDue();
        assert.equal((await ok(zone, path(''))).incident.recipients.length, 3);
      },
    );
    let accepted;
    await t.test(
      '동시 수락은 한 명만 성공, 도착 이전 종료 거절, 119는 통화 기록이 아님',
      async () => {
        const a = await Promise.all(
          [buddy, zone].map((p) => req(p, path('/accept'), 'PUT', {})),
        );
        assert.deepEqual(a.map((x) => x.status).sort(), [200, 409]);
        accepted = a[0].status === 200 ? buddy : zone;
        const inactiveCandidate = a[0].status === 200 ? zone : buddy;
        assert.equal(
          (await ok(inactiveCandidate, path(''))).incident.location,
          null,
        );
        assert.equal(
          (await ok(manager, path(''))).incident.location.latitude,
          37,
        );
        const again = await ok(accepted, path('/accept'), 'PUT', {});
        assert.equal(again.incident.responderId, accepted.id);
        const events = (
          await ok(manager, '/sites/' + siteId + '/timeline?scope=site')
        ).events.filter((e) => e.entityId === caseId);
        assert.equal(
          events.filter((e) => e.type === 'incident.response_delayed').length,
          1,
        );
        const acceptedEvents = events.filter(
          (e) => e.type === 'incident.accepted',
        );
        assert.equal(acceptedEvents.length, 1);
        assert.deepEqual(acceptedEvents[0].details, {
          role: accepted === buddy ? 'buddy' : 'zone',
          responseSeconds: accepted === buddy ? 30 : 0,
        });
        const overdue = async () =>
          (await ok(manager, path(''))).incident.notices.filter(
            (n) => n.type === 'verification_overdue',
          );
        clock += 119999;
        await service.processDue();
        assert.deepEqual(await overdue(), []);
        clock += 1;
        await Promise.all([service.processDue(), service.processDue()]);
        let reminders = await overdue();
        assert.equal(reminders.length, 1);
        assert.equal(reminders[0].userId, manager.id);
        assert.equal(
          (await ok(manager, path(''))).incident.status,
          'responding',
        );
        await service.dispatchPending();
        await service.processDue();
        reminders = await overdue();
        assert.equal(reminders.length, 1);
        assert.equal(reminders[0].status, 'sent');
        assert.equal(
          sent.filter(
            (job) =>
              job.payload.incidentId === caseId &&
              job.payload.type === 'incident_verification_overdue',
          ).length,
          1,
        );
        const incidentEvents = (
          await ok(manager, '/sites/' + siteId + '/timeline?scope=site')
        ).events;
        assert.equal(
          incidentEvents.filter(
            (e) =>
              e.entityId === caseId &&
              e.type === 'incident.verification_overdue',
          ).length,
          1,
        );
        const report = await ok(
          worker,
          '/sites/' + siteId + '/reports/incidents/' + caseId,
        );
        assert.equal(
          report.events.filter(
            (e) => e.type === 'incident.verification_overdue',
          ).length,
          1,
        );
        assert.equal(
          (
            await req(accepted, path('/resolution'), 'PUT', {
              reason: 'onsite_action_completed',
            })
          ).status,
          409,
        );
        const arrived = (await ok(accepted, path('/arrival'), 'PUT')).incident;
        assert.ok(arrived.arrivedAt);
        const intent = { requestId: randomUUID() };
        await ok(accepted, path('/dial-intent'), 'PUT', intent);
        const repeated = (
          await ok(accepted, path('/dial-intent'), 'PUT', intent)
        ).incident;
        assert.equal(repeated.dialIntents.length, 1);
        assert.equal(repeated.dialIntents[0].userId, accepted.id);
        const observed = (
          await ok(accepted, path('/observation'), 'PUT', {
            condition: 'conscious',
          })
        ).incident;
        assert.equal(
          observed.notices.filter(
            (n) => n.type === 'observation' && n.userId === manager.id,
          ).length,
          1,
        );
        const firstAnswer = { requestId: randomUUID(), response: 'okay' };
        await ok(worker, path('/worker-response'), 'PUT', firstAnswer);
        await ok(worker, path('/worker-response'), 'PUT', {
          requestId: randomUUID(),
          response: 'help_needed',
        });
        const replay = await ok(
          worker,
          path('/worker-response'),
          'PUT',
          firstAnswer,
        );
        assert.equal(replay.incident.workerResponse, 'help_needed');
        assert.equal(
          (
            await req(worker, path('/worker-response'), 'PUT', {
              ...firstAnswer,
              response: 'help_needed',
            })
          ).status,
          409,
        );
        const done = (
          await ok(accepted, path('/resolution'), 'PUT', {
            reason: 'onsite_action_completed',
          })
        ).incident;
        assert.equal(done.status, 'closed');
        const handled = (
          await ok(
            worker,
            '/sites/' + siteId + '/reports/incidents?month=2026-10',
          )
        ).incidents.find((row) => row.id === caseId);
        assert.equal(handled.resolution, 'onsite_action_completed');
        assert.equal(handled.responderId, done.responderId);
        assert.ok(handled.responderId);
        assert.equal(done.photoId, null);
        assert.equal(done.location, null);
        assert.equal(
          (await service.reportDetail(siteId, caseId, manager.id)).incident
            .location,
          null,
        );
        await assert.rejects(service.reportDetail(siteId, caseId, other.id));
        assert.deepEqual(
          (await ok(manager, '/incidents/active?siteId=' + siteId)).incidents,
          [],
        );
      },
    );
    await t.test(
      '직접 구조 요청, 수락자 없음·재시도·늦은 본인 응답, 다음 동료 중복 발송 방지',
      async () => {
        const c = await start({
          siteId,
          requestId: randomUUID(),
          source: 'manual_help',
        });
        caseId = c.id;
        assert.equal(c.status, 'calling');
        await ok(buddy, path('/decline'), 'PUT', {});
        assert.equal(
          (await ok(zone, path('/decline'), 'PUT', {})).incident.status,
          'unanswered',
        );
        await ok(worker, path('/retry'), 'PUT', {});
        assert.equal(
          (
            await ok(worker, path('/worker-response'), 'PUT', {
              requestId: randomUUID(),
              response: 'okay',
            })
          ).incident.status,
          'calling',
        );
        // 본인이 괜찮다고 해도 사람 확인은 남는다. 앞서 거절한 동료도 아직 아무도 수락하지 않았으면 갈 수 있다.
        const late = (await ok(buddy, path('/accept'), 'PUT', {})).incident;
        assert.equal(late.status, 'responding');
        assert.equal(late.responderId, buddy.id);
        assert.equal(late.recipients.length, 3);
        await confirmAtSite(buddy);
      },
    );
    await t.test(
      '모두 거절한 응답 없음에서도 새로 생긴 사람을 30초마다 찾고, 다시 누른 도움 요청은 바로 찾으며, 반장이 확인해 닫음',
      async () => {
        const events = async () =>
          (
            await ok(
              manager,
              '/sites/' + siteId + '/timeline?scope=site&limit=100',
            )
          ).events.filter((e) => e.entityId === caseId);
        const count = async (type) =>
          (await events()).filter((e) => e.type === 'incident.' + type).length;
        const invited = async (who) =>
          (await ok(worker, path(''))).incident.recipients.find(
            (r) => r.userId === who.id,
          );
        async function arrive(name) {
          const who = await user(name);
          await db.query(
            "insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'목공','2층')",
            [siteId, who.id],
          );
          await db.query(
            "insert into attendances(user_id,site_id,work_date,checked_in_at,zone) values($1,$2,'2026-10-30',$3,'2층')",
            [who.id, siteId, new Date(clock)],
          );
          return who;
        }
        caseId = (
          await start({
            siteId,
            requestId: randomUUID(),
            source: 'manual_help',
          })
        ).id;
        await ok(buddy, path('/decline'), 'PUT', {});
        await ok(zone, path('/decline'), 'PUT', {});
        const stuck = (await ok(manager, path('/decline'), 'PUT', {})).incident;
        assert.equal(stuck.status, 'unanswered');
        assert.equal(stuck.nextCallAt, null);
        const none = await req(worker, path('/retry'), 'PUT', {});
        assert.equal(none.data.error.code, 'NO_RESPONDER_AVAILABLE');
        assert.equal(await count('retry'), 0);
        // 다시 누른 도움 요청은 새 상황이라 같은 사건에 기록하고, 앞서 거절한 사람까지 바로 다시 부른다.
        const again = await ok(worker, '/incidents', 'POST', {
          siteId,
          requestId: randomUUID(),
          source: 'manual_help',
        });
        assert.equal(again.incident.id, caseId);
        assert.equal(again.incident.status, 'calling');
        assert.equal(await count('help_requested'), 2);
        for (const who of [buddy, zone, manager]) {
          assert.equal((await invited(who)).declinedAt, null);
          await ok(who, path('/decline'), 'PUT', {});
        }
        assert.equal(
          (await ok(worker, path(''))).incident.status,
          'unanswered',
        );
        // 다시 요청(retry)은 거절한 사람을 부르지 않고, 나중에 출근한 사람은 30초 주기에 자동으로 부른다.
        const late = await arrive('검사 늦은 동료');
        clock += 29999;
        await service.processDue();
        assert.equal(await invited(late), undefined);
        clock += 1;
        await service.processDue();
        assert.equal((await ok(worker, path(''))).incident.status, 'calling');
        assert.equal((await invited(late)).role, 'zone');
        assert.ok((await invited(buddy)).declinedAt);
        await ok(late, path('/decline'), 'PUT', {});
        // 새 사람만 찾아 성공한 다시 요청도 누가 요청했는지 남긴다.
        const later = await arrive('검사 더 늦은 동료');
        assert.equal(
          (await ok(worker, path('/retry'), 'PUT', {})).incident.status,
          'calling',
        );
        assert.ok(await invited(later));
        assert.equal(await count('retry'), 1);
        await ok(later, path('/decline'), 'PUT', {});
        // 작업 확인 카드의 "도움 필요"도 새 상황으로 앞서 부른 사람 모두를 다시 부른다.
        assert.equal(
          (
            await ok(worker, path('/worker-response'), 'PUT', {
              requestId: randomUUID(),
              response: 'help_needed',
            })
          ).incident.status,
          'calling',
        );
        assert.equal(await count('help_requested'), 3);
        for (const who of [buddy, zone, manager, late, later]) {
          assert.equal((await invited(who)).declinedAt, null);
          await ok(who, path('/decline'), 'PUT', {});
        }
        assert.equal(
          (await ok(worker, path(''))).incident.status,
          'unanswered',
        );
        // 당사자가 퇴근하면 자동으로 찾기를 멈춘다.
        await db.query(
          'UPDATE attendances SET checked_out_at=$3 WHERE site_id=$1 AND user_id=$2',
          [siteId, worker.id, new Date(clock)],
        );
        clock += 30000;
        await service.processDue();
        assert.equal(
          (
            await db.query('select next_call_at from incidents where id=$1', [
              caseId,
            ])
          ).rows[0].next_call_at,
          null,
        );
        await db.query(
          'UPDATE attendances SET checked_out_at=NULL WHERE site_id=$1 AND user_id=$2',
          [siteId, worker.id],
        );
        await db.query(
          'UPDATE attendances SET checked_out_at=$3 WHERE site_id=$1 AND user_id=ANY($2::uuid[])',
          [siteId, [late.id, later.id], new Date(clock)],
        );
        // 반장만 수락자 없이 닫을 수 있고, 도착 기록이 없어 사진은 받지 않는다.
        const closing = { reason: 'no_help_needed' };
        assert.equal(
          (await req(buddy, path('/resolution'), 'PUT', closing)).status,
          403,
        );
        assert.equal(
          (
            await req(manager, path('/resolution'), 'PUT', {
              ...closing,
              photoId: randomUUID(),
            })
          ).status,
          409,
        );
        const closed = (await ok(manager, path('/resolution'), 'PUT', closing))
          .incident;
        assert.equal(closed.status, 'closed');
        assert.equal(closed.resolution, 'no_help_needed');
        assert.equal(
          (await ok(manager, path('/resolution'), 'PUT', closing)).incident
            .closedAt,
          closed.closedAt,
        );
        const record = (await events()).find(
          (e) => e.type === 'incident.closed',
        );
        assert.equal(record.source, 'human');
        assert.equal(record.details.withoutResponder, true);
        const listed = (
          await ok(
            worker,
            '/sites/' + siteId + '/reports/incidents?month=2026-10',
          )
        ).incidents.find((row) => row.id === closed.id);
        assert.equal(listed.resolution, 'no_help_needed');
        assert.equal(listed.responderId, null);
        assert.equal(
          (await ok(worker, '/incidents/active?siteId=' + siteId)).incidents
            .length,
          0,
        );
        // 다음 시험이 자기 사건의 발송만 보도록 이 사건의 알림을 모두 보낸다.
        while (
          (
            await db.query(
              "select 1 from incident_pushes where status='queued' and next_attempt_at <= $1 limit 1",
              [new Date(clock)],
            )
          ).rowCount
        ) {
          await service.dispatchPending();
        }
      },
    );
    await t.test(
      '수락자 없음이면 반장에게 바로 따로 알리고, 1분마다 처음 부른 동료를 다시 울림(거절했어도). 누가 수락하면 멈춤',
      async () => {
        const mine = (type, who) =>
          sent.filter(
            (job) =>
              job.payload.incidentId === caseId &&
              job.payload.type === type &&
              (!who || job.payload.recipientId === who.id),
          ).length;
        const reminded = async () =>
          (
            await ok(
              manager,
              '/sites/' + siteId + '/timeline?scope=site&limit=100',
            )
          ).events.filter(
            (e) =>
              e.entityId === caseId &&
              e.type === 'incident.unanswered_reminded',
          ).length;
        const drain = async () => {
          for (let i = 0; i < 5; i++) await service.dispatchPending();
        };
        caseId = (
          await start({
            siteId,
            requestId: randomUUID(),
            source: 'manual_help',
          })
        ).id;
        clock += 30000;
        await service.processDue();
        assert.equal((await ok(worker, path(''))).incident.status, 'calling');
        await drain();
        assert.equal(mine('incident_alert', zone), 1);
        // 같은 구역에 더 부를 사람이 없다. 본인이 아무것도 누르지 못해도 반장에게 바로 알린다.
        clock += 30000;
        await service.processDue();
        assert.equal(
          (await ok(worker, path(''))).incident.status,
          'unanswered',
        );
        await drain();
        assert.equal(mine('incident_unanswered', manager), 1);
        assert.equal(mine('incident_unanswered'), 1);
        // 30초 뒤에는 새 사람만 찾고 다시 울리지 않는다.
        clock += 30000;
        await service.processDue();
        await drain();
        assert.equal(await reminded(), 0);
        assert.equal(mine('incident_alert', buddy), 1);
        // 1분이 되면 처음 부른 동료는 같은 호출로, 반장은 "아무도 수락하지 않았어요"로 다시 울린다.
        clock += 30000;
        await service.processDue();
        await drain();
        assert.equal(await reminded(), 1);
        assert.equal(mine('incident_alert', buddy), 2);
        assert.equal(mine('incident_alert', zone), 2);
        assert.equal(mine('incident_alert', manager), 1);
        assert.equal(mine('incident_unanswered', manager), 2);
        assert.equal(
          (await ok(worker, path(''))).incident.status,
          'unanswered',
        );
        // 거절한 사람도 1분 뒤에는 다시 울린다. 그사이 갈 수 있게 됐을 수 있다.
        await ok(zone, path('/decline'), 'PUT', {});
        clock += 30000;
        await service.processDue();
        clock += 30000;
        await service.processDue();
        await drain();
        assert.equal(await reminded(), 2);
        assert.equal(mine('incident_alert', buddy), 3);
        assert.equal(mine('incident_alert', zone), 3);
        assert.equal(mine('incident_unanswered', manager), 3);
        // 고위험 작업 중인 사람은 지정 동료여도 처음 호출만 받는다. 반장에게는 계속 알린다.
        await db.query(
          "UPDATE attendances SET high_risk_task='비계', high_risk_started_at=$3 WHERE site_id=$1 AND user_id=$2",
          [siteId, buddy.id, new Date(clock)],
        );
        clock += 30000;
        await service.processDue();
        clock += 30000;
        await service.processDue();
        await drain();
        assert.equal(await reminded(), 3);
        assert.equal(mine('incident_alert', buddy), 3);
        assert.equal(mine('incident_alert', zone), 4);
        assert.equal(mine('incident_unanswered', manager), 4);
        await db.query(
          'UPDATE attendances SET high_risk_task=NULL, high_risk_started_at=NULL WHERE site_id=$1 AND user_id=$2',
          [siteId, buddy.id],
        );
        // 누가 수락하면 멈춘다. 이미 쌓인 반장 알림도 보내지 않는다.
        clock += 30000;
        await service.processDue();
        clock += 30000;
        await service.processDue();
        await ok(buddy, path('/accept'), 'PUT', {});
        await drain();
        assert.equal(mine('incident_unanswered', manager), 4);
        // 함께 불린 사람 가운데 거절하지 않은 사람(반장)에게만 누가 가는지 알린다. 수락한 사람·거절한 사람은 받지 않는다.
        assert.equal(mine('incident_taken', manager), 1);
        assert.equal(mine('incident_taken', zone), 0);
        assert.equal(mine('incident_taken', buddy), 0);
        assert.equal(
          sent.find(
            (job) =>
              job.payload.incidentId === caseId &&
              job.payload.type === 'incident_taken',
          ).payload.responderId,
          buddy.id,
        );
        const stopped = (await ok(manager, path(''))).incident.notices.find(
          (n) => n.type === 'unanswered',
        );
        assert.equal(stopped.status, 'cancelled');
        clock += 60000;
        await service.processDue();
        await drain();
        assert.equal(await reminded(), 4);
        assert.equal(mine('incident_alert', buddy), 3);
        await ok(buddy, path('/arrival'), 'PUT', {});
        // 본인이 괜찮다고 답하면 모두에게 알리되, 가는 사람이 누군지 담아 앱이 그 사람에게만 소리를 내게 한다.
        await ok(worker, path('/worker-response'), 'PUT', {
          requestId: randomUUID(),
          response: 'okay',
        });
        await drain();
        const safe = sent.filter(
          (job) =>
            job.payload.incidentId === caseId &&
            job.payload.type === 'incident_worker_safe',
        );
        assert.deepEqual(
          safe.map((job) => job.payload.recipientId).sort(),
          [buddy.id, manager.id, zone.id].sort(),
        );
        assert.ok(safe.every((job) => job.payload.responderId === buddy.id));
        await ok(buddy, path('/observation'), 'PUT', {
          condition: 'appears_safe',
        });
        await ok(buddy, path('/resolution'), 'PUT', {
          reason: 'no_help_needed',
        });
        await drain();
      },
    );
    await t.test(
      '거절한 사람도 아무도 수락하지 않은 동안은 나중에 수락할 수 있음(수락자 없음 알림을 받은 반장 포함). 다른 사람이 이미 수락했으면 막힘',
      async () => {
        const count = async (type) =>
          (
            await ok(
              manager,
              '/sites/' + siteId + '/timeline?scope=site&limit=100',
            )
          ).events.filter(
            (e) => e.entityId === caseId && e.type === 'incident.' + type,
          ).length;
        caseId = (
          await start({
            siteId,
            requestId: randomUUID(),
            source: 'manual_help',
            location: { latitude: 37, longitude: 127, accuracyMeters: 9 },
          })
        ).id;
        await ok(buddy, path('/decline'), 'PUT', {});
        await ok(zone, path('/decline'), 'PUT', {});
        const stuck = (await ok(manager, path('/decline'), 'PUT', {})).incident;
        assert.equal(stuck.status, 'unanswered');
        for (let i = 0; i < 5; i++) await service.dispatchPending();
        // 거절한 동료도 다시 수락할 수 있으니 어디로 가야 하는지 본다.
        assert.ok((await ok(zone, path(''))).incident.location);
        // 다시 거절해도 바뀌는 것이 없다.
        await ok(manager, path('/decline'), 'PUT', {});
        assert.equal(await count('declined'), 3);
        // "아무도 수락하지 않았어요"를 받은 반장이 직접 확인하러 간다.
        const going = (await ok(manager, path('/accept'), 'PUT', {})).incident;
        assert.equal(going.status, 'responding');
        assert.equal(going.responderId, manager.id);
        const answer = going.recipients.find((r) => r.userId === manager.id);
        assert.ok(answer.acceptedAt);
        assert.equal(answer.declinedAt, null);
        // 앞선 거절은 타임라인에 그대로 남는다.
        assert.equal(await count('declined'), 3);
        assert.equal(await count('accepted'), 1);
        // 이미 누가 가고 있으면 다른 사람은 수락할 수 없고, 위치도 더 보지 않는다.
        assert.equal(
          (await req(buddy, path('/accept'), 'PUT', {})).status,
          409,
        );
        assert.equal((await ok(zone, path(''))).incident.location, null);
        await confirmAtSite(manager);
        for (let i = 0; i < 5; i++) await service.dispatchPending();
      },
    );
    await t.test(
      '기기 토큰 무효·푸시 장애·수동 복구 후에도 수신 증거는 단말이 보낼 때만 기록',
      async () => {
        // Drain previous closures so each assertion observes only the new incident.
        await service.dispatchPending();
        caseId = (await start()).id;
        clock += 15000;
        await service.processDue();
        const buddyToken = 'test-' + buddy.id;
        const managerToken = 'test-' + manager.id;
        mockDelivery = async (tokens) => {
          if (tokens.includes(buddyToken))
            return { accepted: false, invalidTokens: [buddyToken] };
          if (tokens.includes(managerToken))
            throw new Error('simulated transport failure');
          return { accepted: true, invalidTokens: [] };
        };
        const recipient = async (who) =>
          (await ok(manager, path(''))).incident.recipients.find(
            (row) => row.userId === who.id,
          );
        await service.dispatchPending();
        assert.equal((await recipient(manager)).delivery, 'queued');
        assert.equal(
          (
            await db.query('select id from push_devices where user_id=$1', [
              buddy.id,
            ])
          ).rowCount,
          0,
        );
        clock += 2000;
        await service.dispatchPending();
        assert.equal((await recipient(buddy)).delivery, 'unavailable');
        clock += 4000;
        await service.dispatchPending();
        assert.equal((await recipient(manager)).delivery, 'failed');
        const attempts = sent.filter(
          (job) =>
            job.payload.incidentId === caseId &&
            job.tokens.includes(managerToken),
        );
        assert.deepEqual(
          attempts.map((job) => job.ttl),
          [30000, 30000, 30000],
        );
        assert.equal((await recipient(manager)).receivedAt, null);
        assert.equal((await recipient(manager)).sentAt, null);
        clock += 24000;
        await service.processDue();
        await ok(zone, path('/decline'), 'PUT', {});
        assert.equal(
          (await ok(worker, path(''))).incident.status,
          'unanswered',
        );
        mockDelivery = async () => ({ accepted: true, invalidTokens: [] });
        await ok(buddy, '/push-devices/' + randomUUID(), 'PUT', {
          fcmToken: 'new-' + buddy.id,
        });
        await ok(worker, path('/retry'), 'PUT', {});
        await service.dispatchPending();
        assert.equal((await recipient(buddy)).delivery, 'sent');
        assert.equal((await recipient(manager)).delivery, 'sent');
        assert.equal((await recipient(manager)).receivedAt, null);
        await ok(worker, path('/worker-response'), 'PUT', {
          requestId: randomUUID(),
          response: 'okay',
        });
        await confirmAtSite(buddy);
      },
    );
    await t.test(
      '도착·상태 기록 후에만 대응 마무리, 현장 사진은 당사자·수락자·해당 현장 반장만 열람',
      async () => {
        caseId = (
          await start({
            siteId,
            requestId: randomUUID(),
            source: 'manual_help',
          })
        ).id;
        await ok(buddy, path('/accept'), 'PUT');
        await ok(buddy, path('/arrival'), 'PUT');
        const photoId = randomUUID(),
          wrongPhotoId = randomUUID();
        await db.query(
          "INSERT INTO photos(id,site_id,owner_id,purpose,bytes) VALUES($1,$2,$3,'incident_scene',$4),($5,$2,$6,'incident_scene',$4)",
          [
            photoId,
            siteId,
            buddy.id,
            Buffer.from([255, 216, 255, 217]),
            wrongPhotoId,
            zone.id,
          ],
        );
        const resolution = { reason: 'handoff_confirmed', photoId };
        assert.equal(
          (await req(buddy, path('/resolution'), 'PUT', resolution)).status,
          409,
        );
        await ok(buddy, path('/observation'), 'PUT', { condition: 'immobile' });
        await db.query('UPDATE photos SET created_at=$1 WHERE id=$2', [
          new Date(clock - 1),
          photoId,
        ]);
        const stale = await req(buddy, path('/resolution'), 'PUT', resolution);
        assert.equal(stale.status, 409);
        assert.equal(stale.data.error.code, 'PHOTO_BEFORE_ARRIVAL');
        await db.query('UPDATE photos SET created_at=$1 WHERE id=$2', [
          new Date(clock),
          photoId,
        ]);
        clock += 120000;
        await service.processDue();
        assert.ok(
          !(await ok(manager, path(''))).incident.notices.some(
            (n) => n.type === 'verification_overdue',
          ),
        );
        assert.equal(
          (
            await req(buddy, path('/resolution'), 'PUT', {
              ...resolution,
              photoId: wrongPhotoId,
            })
          ).status,
          404,
        );
        assert.equal(
          (await ok(buddy, path('/resolution'), 'PUT', resolution)).incident
            .photoId,
          photoId,
        );
        assert.equal(
          (await ok(buddy, path('/resolution'), 'PUT', resolution)).incident
            .photoId,
          photoId,
        );
        const photoStatus = async (person) => {
          const response = await fetch(
            base + '/sites/' + siteId + '/photos/' + photoId,
            { headers: { Authorization: 'Bearer ' + person.token } },
          );
          await response.arrayBuffer();
          return response.status;
        };
        assert.deepEqual(
          await Promise.all(
            [worker, buddy, manager, zone, other].map(photoStatus),
          ),
          [200, 200, 200, 404, 403],
        );
      },
    );
    await t.test(
      '고위험 작업 중인 동료도 호출 구역에 들면 함께 울리고 반장·119 경로 유지',
      async () => {
        await db.query(
          "UPDATE attendances SET high_risk_task='비계', high_risk_started_at=$3 WHERE site_id=$1 AND user_id=$2",
          [siteId, zone.id, new Date(clock)],
        );
        caseId = (await start()).id;
        clock += 15000;
        await service.processDue();
        clock += 30000;
        await service.processDue();
        const pending = (await ok(worker, path(''))).incident;
        // 고위험 작업 여부는 본인이 누른 버튼으로만 안다. 일단 울리고, 갈지는 본인이 정한다(12/10).
        assert.equal(pending.status, 'calling');
        assert.ok(pending.recipients.some((r) => r.userId === manager.id));
        assert.ok(pending.recipients.some((r) => r.userId === zone.id));
        const dial = (
          await ok(worker, path('/dial-intent'), 'PUT', {
            requestId: randomUUID(),
          })
        ).incident;
        assert.equal(dial.dialIntents.length, 1);
        assert.equal(dial.status, 'calling');
        // 울린 사람은 위치를 보고 수락할 수 있다. 울리기만 하고 막으면 "요청 상태가 바뀌었어요"만 뜬다.
        assert.ok((await ok(zone, path(''))).incident.location);
        await confirmAtSite(zone);
      },
    );
    await t.test(
      '오프라인 충격 시각·119 복원, 만료 이후에도 유효한 호출 발송, 반대 응답 후 안전 알림 취소',
      async () => {
        const detectedAt = new Date(clock - 130000).toISOString();
        const call = await start({ ...startBody(), detectedAt });
        caseId = call.id;
        assert.equal(call.createdAt, detectedAt);
        assert.equal(call.status, 'calling');
        assert.equal(call.location, null);
        clock += 31000;
        await ok(worker, path('/worker-response'), 'PUT', {
          requestId: randomUUID(),
          response: 'okay',
        });
        await ok(worker, path('/worker-response'), 'PUT', {
          requestId: randomUUID(),
          response: 'help_needed',
        });
        // The production dispatcher consumes at most eight jobs per tick.
        while (
          (
            await db.query(
              "select 1 from incident_pushes where status='queued' and next_attempt_at <= $1 limit 1",
              [new Date(clock)],
            )
          ).rowCount
        ) {
          await service.dispatchPending();
        }
        const notices = (await ok(worker, path(''))).incident;
        assert.ok(notices.recipients.some((r) => r.delivery === 'sent'));
        assert.ok(
          notices.notices
            .filter((n) => n.type === 'worker_safe')
            .every((n) => n.status === 'cancelled'),
        );
        const openedAt = new Date(clock).toISOString();
        clock += 1000;
        await confirmAtSite(manager);
        clock += 30000;
        const late = await ok(worker, path('/dial-intent'), 'PUT', {
          requestId: randomUUID(),
          openedAt,
        });
        assert.equal(late.incident.dialIntents[0].openedAt, openedAt);
        assert.equal(
          (
            await req(worker, path('/dial-intent'), 'PUT', {
              requestId: randomUUID(),
              openedAt: new Date(clock).toISOString(),
            })
          ).status,
          409,
        );
      },
    );
    await t.test(
      '수락 동료 퇴근 또는 직접 구조 요청 시 반장이 원 사건을 이어받음',
      async () => {
        for (const why of ['checkout', 'distress']) {
          const original = await start({
            siteId,
            source: 'manual_help',
            requestId: randomUUID(),
          });
          caseId = original.id;
          await ok(buddy, path('/accept'), 'PUT', {});
          let second;
          if (why === 'checkout')
            await db.query(
              'UPDATE attendances SET checked_out_at=$3 WHERE site_id=$1 AND user_id=$2',
              [siteId, buddy.id, new Date(clock)],
            );
          else
            second = (
              await ok(buddy, '/incidents', 'POST', {
                siteId,
                source: 'manual_help',
                requestId: randomUUID(),
              })
            ).incident;
          await service.processDue();
          const active = (await ok(manager, path(''))).incident;
          assert.equal(active.responderId, null);
          assert.ok(
            active.recipients.find((r) => r.userId === buddy.id)?.declinedAt,
          );
          await confirmAtSite(manager);
          if (second) {
            caseId = second.id;
            await confirmAtSite(manager);
          }
          await db.query(
            'UPDATE attendances SET checked_out_at=NULL WHERE site_id=$1 AND user_id=$2',
            [siteId, buddy.id],
          );
        }
      },
    );
    await t.test(
      '공용 단말 계정·토큰이 함께 바뀌어도 계정별 기기 등록과 도용 거부',
      async () => {
        const deviceA = randomUUID(),
          deviceB = randomUUID();
        await ok(worker, '/push-devices/' + deviceA, 'PUT', {
          fcmToken: 'offline-A-' + deviceA,
        });
        assert.equal(
          (
            await req(zone, '/push-devices/' + deviceA, 'PUT', {
              fcmToken: 'rotated-B-' + deviceB,
            })
          ).status,
          409,
        );
        await ok(zone, '/push-devices/' + deviceB, 'PUT', {
          fcmToken: 'rotated-B-' + deviceB,
        });
        await ok(worker, '/push-devices/' + deviceB, 'DELETE');
        const { rows } = await db.query(
          'select user_id, fcm_token from push_devices where id=$1',
          [deviceB],
        );
        assert.deepEqual(rows, [
          { user_id: zone.id, fcm_token: 'rotated-B-' + deviceB },
        ]);
      },
    );
    await t.test(
      '응답 없음인 채 다음 날 새 충격: 오늘 근무·새 위치·더 큰 충격으로 바꾸고 15초 본인 확인 뒤 앞서 거절한 사람까지 다시 부름',
      async () => {
        const people = [manager, buddy, zone];
        caseId = (await start()).id;
        clock += 15000;
        await service.processDue();
        for (let round = 0; round < 5; round++) {
          const current = (await ok(worker, path(''))).incident;
          if (current.status === 'unanswered') break;
          for (const r of current.recipients.filter((r) => !r.declinedAt))
            await ok(
              people.find((p) => p.id === r.userId),
              path('/decline'),
              'PUT',
              {},
            );
        }
        assert.equal(
          (await ok(worker, path(''))).incident.status,
          'unanswered',
        );
        // 작업자와 다른 동료가 퇴근하고 다음 날 다시 출근한다. 오늘 짝은 어제 '같은 구역' 동료다.
        await db.query(
          'UPDATE attendances SET checked_out_at=$2 WHERE site_id=$1 AND checked_out_at IS NULL',
          [siteId, new Date(clock)],
        );
        clock += 86400000;
        const today = async (who, partner) =>
          (
            await db.query(
              "insert into attendances(user_id,site_id,work_date,checked_in_at,zone,buddy_user_id) values($1,$2,'2026-10-31',$3,'3층',$4) returning id",
              [who.id, siteId, new Date(clock), partner?.id ?? null],
            )
          ).rows[0].id;
        const shift = await today(worker, zone);
        await today(zone);
        const moved = (
          await ok(worker, '/incidents', 'POST', {
            ...startBody(),
            peakG: 5.5,
            location: { latitude: 37.5, longitude: 127.5, accuracyMeters: 5 },
          })
        ).incident;
        assert.equal(moved.id, caseId);
        assert.equal(moved.status, 'awaiting_worker');
        const [row] = (
          await db.query(
            'select attendance_id, zone, buddy_id, peak_g, location from incidents where id=$1',
            [caseId],
          )
        ).rows;
        assert.equal(row.attendance_id, shift);
        assert.equal(row.zone, '3층');
        assert.equal(row.buddy_id, zone.id);
        assert.equal(row.peak_g, 5.5);
        assert.equal(row.location.latitude, 37.5);
        clock += 14999;
        await service.processDue();
        assert.equal(
          (await ok(worker, path(''))).incident.status,
          'awaiting_worker',
        );
        clock += 1;
        await service.processDue();
        const called = (await ok(worker, path(''))).incident;
        assert.equal(called.status, 'calling');
        for (const who of [manager, zone])
          assert.equal(
            called.recipients.find((r) => r.userId === who.id).declinedAt,
            null,
          );
        await confirmAtSite(zone);
        assert.equal((await ok(worker, path(''))).incident.status, 'closed');
      },
    );
    await t.test(
      '다시 요청은 보낼 때 대응할 수 없어 취소됐던 알림도 다시 보냄',
      async () => {
        caseId = (
          await start({
            siteId,
            requestId: randomUUID(),
            source: 'manual_help',
          })
        ).id;
        // 오늘 짝이 거절하면 부를 사람이 없어 응답 없음. 반장 초대는 남아 있다.
        await ok(zone, path('/decline'), 'PUT', {});
        assert.equal(
          (await ok(worker, path(''))).incident.status,
          'unanswered',
        );
        const managerAlert = async () =>
          (
            await db.query(
              "select status from incident_pushes where incident_id=$1 and user_id=$2 and type='alert'",
              [caseId, manager.id],
            )
          ).rows[0].status;
        await db.query(
          "update incident_pushes set status='cancelled' where incident_id=$1 and user_id=$2 and type='alert'",
          [caseId, manager.id],
        );
        assert.equal(
          (await ok(worker, path('/retry'), 'PUT', {})).incident.status,
          'calling',
        );
        assert.equal(await managerAlert(), 'queued');
        await confirmAtSite(manager);
      },
    );
    await t.test(
      '응답 없음에서 본인이 괜찮다고 답하면 새로 출근한 동료를 더 부르지 않음',
      async () => {
        caseId = (
          await start({
            siteId,
            requestId: randomUUID(),
            source: 'manual_help',
          })
        ).id;
        await ok(zone, path('/decline'), 'PUT', {});
        await ok(manager, path('/decline'), 'PUT', {});
        assert.equal(
          (await ok(worker, path(''))).incident.status,
          'unanswered',
        );
        await ok(worker, path('/worker-response'), 'PUT', {
          requestId: randomUUID(),
          response: 'okay',
        });
        const fresh = await user('검사 새 출근 동료');
        await db.query(
          "insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'목공','3층')",
          [siteId, fresh.id],
        );
        await db.query(
          "insert into attendances(user_id,site_id,work_date,checked_in_at,zone) values($1,$2,'2026-10-31',$3,'3층')",
          [fresh.id, siteId, new Date(clock)],
        );
        clock += 30000;
        await service.processDue();
        const after = (await ok(worker, path(''))).incident;
        assert.equal(after.status, 'unanswered');
        assert.ok(!after.recipients.some((r) => r.userId === fresh.id));
        assert.equal(
          (
            await ok(manager, path('/resolution'), 'PUT', {
              reason: 'no_help_needed',
            })
          ).incident.status,
          'closed',
        );
      },
    );
    await t.test(
      '폰 시계가 서버와 조금 달라도 충격·수신을 버리지 않고 서버 기준 시각으로 기록, 기기 시각은 따로 남김',
      async () => {
        const ahead = new Date(clock + 5000).toISOString();
        const call = await start({ ...startBody(), detectedAt: ahead });
        caseId = call.id;
        assert.equal(call.status, 'awaiting_worker');
        assert.equal(call.createdAt, new Date(clock).toISOString());
        const [signal] = (
          await db.query(
            "select details from audit_events where entity_id=$1 and type='incident.signal_detected'",
            [caseId],
          )
        ).rows;
        assert.equal(signal.details.detectedAt, new Date(clock).toISOString());
        assert.equal(signal.details.deviceTime, ahead);
        // 폰이 조금 느려 호출 요청보다 이른 수신 시각을 보내도 요청 시각으로 기록한다.
        clock += 15000;
        await service.processDue();
        await ok(zone, path('/receipt'), 'PUT', {
          stage: 'received',
          occurredAt: new Date(clock - 2000).toISOString(),
        });
        assert.equal(
          (await ok(worker, path(''))).incident.recipients.find(
            (r) => r.userId === zone.id,
          ).receivedAt,
          new Date(clock).toISOString(),
        );
        await confirmAtSite(zone);
      },
    );
    await t.test(
      '퇴근을 누르지 않은 채 출근 24시간이 지난 근무는 짝·같은 구역 동료로 부르지 않음',
      async () => {
        await db.query(
          'UPDATE attendances SET checked_out_at=$2 WHERE site_id=$1 AND checked_out_at IS NULL',
          [siteId, new Date(clock)],
        );
        clock += 86400000;
        const stale = await user('검사 퇴근 누락 동료');
        await db.query(
          "insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'목공','3층')",
          [siteId, stale.id],
        );
        const shift = (who, day, at, partner) =>
          db.query(
            "insert into attendances(user_id,site_id,work_date,checked_in_at,zone,buddy_user_id) values($1,$2,$3,$4,'3층',$5)",
            [who.id, siteId, day, new Date(at), partner?.id ?? null],
          );
        // 어제 출근하고 퇴근을 누르지 않은 동료가 오늘 짝으로 남아 있다.
        await shift(stale, '2026-10-31', clock - 86400000 - 1000);
        await shift(worker, '2026-11-01', clock, stale);
        await shift(zone, '2026-11-01', clock);
        caseId = (
          await start({
            siteId,
            requestId: randomUUID(),
            source: 'manual_help',
          })
        ).id;
        const invited = async () =>
          (await ok(worker, path(''))).incident.recipients.map((r) => r.userId);
        assert.deepEqual(await invited(), [manager.id]);
        clock += 30000;
        await service.processDue();
        assert.deepEqual(
          (await invited()).sort(),
          [manager.id, zone.id].sort(),
        );
        await ok(zone, path('/decline'), 'PUT', {});
        await ok(manager, path('/decline'), 'PUT', {});
        const after = (await ok(worker, path(''))).incident;
        assert.equal(after.status, 'unanswered');
        assert.ok(!after.recipients.some((r) => r.userId === stale.id));
        await ok(manager, path('/resolution'), 'PUT', {
          reason: 'no_help_needed',
        });
      },
    );
    await t.test(
      '호출·대응 중에 온 새 충격·도움 요청도 기록하고 부른 사람에게 다시 알림',
      async () => {
        await db.query(
          'update attendances set buddy_user_id=$2 where user_id=$1 and checked_out_at is null',
          [worker.id, zone.id],
        );
        caseId = (await start()).id;
        clock += 15000;
        await service.processDue();
        const alerts = async () =>
          Object.fromEntries(
            (
              await db.query(
                "select user_id, status from incident_pushes where incident_id=$1 and type='alert'",
                [caseId],
              )
            ).rows.map((r) => [r.user_id, r.status]),
          );
        const sendAll = () =>
          db.query(
            "update incident_pushes set status='sent' where incident_id=$1 and type='alert'",
            [caseId],
          );
        const count = async (type) =>
          (
            await db.query(
              'select count(*)::int as n from audit_events where entity_id=$1 and type=$2',
              [caseId, type],
            )
          ).rows[0].n;
        const row = async () =>
          (
            await db.query(
              'select worker_response, peak_g from incidents where id=$1',
              [caseId],
            )
          ).rows[0];
        assert.deepEqual(await alerts(), {
          [manager.id]: 'queued',
          [zone.id]: 'queued',
        });
        await sendAll();
        // 본인이 괜찮다고 답한 뒤 더 큰 충격이 온다.
        await ok(worker, path('/worker-response'), 'PUT', {
          requestId: randomUUID(),
          response: 'okay',
        });
        clock += 1000;
        const again = (
          await ok(worker, '/incidents', 'POST', { ...startBody(), peakG: 6.1 })
        ).incident;
        assert.equal(again.id, caseId);
        assert.equal(again.status, 'calling');
        assert.equal(await count('incident.signal_detected'), 2);
        assert.deepEqual(await row(), { worker_response: null, peak_g: 6.1 });
        assert.deepEqual(await alerts(), {
          [manager.id]: 'queued',
          [zone.id]: 'queued',
        });
        await sendAll();
        // 동료가 수락한 뒤 본인이 도움을 요청하면 반장에게만 다시 알린다.
        await ok(zone, path('/accept'), 'PUT', {});
        await ok(worker, path('/worker-response'), 'PUT', {
          requestId: randomUUID(),
          response: 'help_needed',
        });
        assert.equal((await row()).worker_response, 'help_needed');
        assert.deepEqual(await alerts(), {
          [manager.id]: 'queued',
          [zone.id]: 'sent',
        });
        await sendAll();
        // 도움 요청을 한 번 더 보내도 기록하고 반장에게 다시 알린다.
        await ok(worker, '/incidents', 'POST', {
          siteId,
          requestId: randomUUID(),
          source: 'manual_help',
        });
        assert.equal(await count('incident.help_requested'), 2);
        assert.equal((await alerts())[manager.id], 'queued');
        await ok(zone, path('/arrival'), 'PUT', {});
        await ok(zone, path('/observation'), 'PUT', {
          condition: 'appears_safe',
        });
        await ok(zone, path('/resolution'), 'PUT', {
          reason: 'no_help_needed',
        });
      },
    );
    await t.test(
      '같은 작업동의 가장 가까운 동료만 먼저 호출하고 수락 뒤 신고 좌표 제공',
      async () => {
        const outOfBuilding = await user('다른 작업동 동료');
        const capturedAt = new Date().toISOString();
        clock = Date.parse(capturedAt) + 1000;
        await service.dispatchPending();
        // 앞 시험이 기기 토큰을 옮겼을 수 있어 가장 가까운 동료의 기기를 새로 등록한다.
        await ok(zone, '/push-devices/' + randomUUID(), 'PUT', {
          fcmToken: 'nearest-' + zone.id,
        });
        // 앞 시험이 퇴근시킨 사람은 이 시험용 근무를 새로 연다.
        for (const who of [worker, buddy, zone]) {
          const { rowCount } = await db.query(
            'select 1 from attendances where site_id=$1 and user_id=$2 and checked_out_at is null',
            [siteId, who.id],
          );
          if (!rowCount)
            await db.query(
              "insert into attendances(user_id,site_id,work_date,checked_in_at,zone) values($1,$2,'2026-11-20',$3,'A동')",
              [who.id, siteId, new Date(clock - 60_000)],
            );
        }
        await db.query(
          "insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'목공','B동')",
          [siteId, outOfBuilding.id],
        );
        await db.query(
          "insert into attendances(user_id,site_id,work_date,checked_in_at,zone) values($1,$2,'2026-10-30',$3,'B동')",
          [outOfBuilding.id, siteId, new Date(clock - 60_000)],
        );
        // 앞 시험에서 만든 다른 동료는 이 작업동 후보에서 뺀다.
        await db.query(
          "update attendances set zone='C동' where site_id=$1 and checked_out_at is null and not (user_id=any($2::uuid[]))",
          [siteId, [worker.id, buddy.id, zone.id, outOfBuilding.id]],
        );
        await db.query(
          'update attendances set zone=$2 where site_id=$1 and user_id=any($3::uuid[])',
          [siteId, 'A동', [worker.id, buddy.id, zone.id]],
        );
        // 같은 동이면 층·세부 위치를 달리 적어도 후보다.
        await db.query(
          "update attendances set zone='a동 3층 슬래브' where site_id=$1 and user_id=$2 and checked_out_at is null",
          [siteId, zone.id],
        );
        await db.query(
          'update attendances set checked_in_at=$2, high_risk_task=null, high_risk_started_at=null where site_id=$1 and user_id=$3 and checked_out_at is null',
          [siteId, new Date(clock - 60_000), zone.id],
        );
        for (const [who, latitude] of [
          [buddy, 37.001],
          [zone, 37.00027],
          [outOfBuilding, 37.00001],
        ]) {
          const {
            rows: [shift],
          } = await db.query(
            'select id from attendances where site_id=$1 and user_id=$2 and checked_out_at is null',
            [siteId, who.id],
          );
          await ok(who, '/attendances/' + shift.id + '/device-status', 'PUT', {
            state: 'carried',
            observedAt: capturedAt,
            location: {
              latitude,
              longitude: 127,
              accuracyMeters: 4,
              capturedAt,
            },
          });
        }
        const location = {
          latitude: 37,
          longitude: 127,
          accuracyMeters: 5,
          capturedAt,
        };
        const incident = await start({
          ...startBody(),
          source: 'manual_help',
          location,
        });
        caseId = incident.id;
        assert.deepEqual(
          incident.recipients.map(({ userId }) => userId),
          [zone.id],
        );
        assert.equal((await req(buddy, path(''))).status, 404);
        assert.equal((await req(outOfBuilding, path(''))).status, 404);
        // 앞 시험이 남긴 알림이 먼저 나가므로 한 번에 8개씩 다 나갈 때까지 보낸다.
        for (let i = 0; i < 5; i++) await service.dispatchPending();
        assert.deepEqual(
          sent
            .filter(
              ({ payload }) =>
                payload.incidentId === caseId &&
                payload.type === 'incident_alert',
            )
            .map(({ payload }) => payload.recipientId),
          [zone.id],
        );
        const accepted = (await ok(zone, path('/accept'), 'PUT', {})).incident;
        assert.equal(accepted.status, 'responding');
        assert.equal(accepted.responderId, zone.id);
        assert.deepEqual(accepted.location, location);
        await ok(zone, path('/arrival'), 'PUT', {});
        await ok(zone, path('/observation'), 'PUT', {
          condition: 'appears_safe',
        });
        await ok(zone, path('/resolution'), 'PUT', {
          reason: 'no_help_needed',
        });
        // 이 시험의 다른 동 동료는 다음 시험(B동)의 호출 구역에 들어가지 않게 퇴근시킨다.
        await db.query(
          'UPDATE attendances SET checked_out_at=$2 WHERE site_id=$1 AND user_id=$3 AND checked_out_at is null',
          [siteId, new Date(clock), outOfBuilding.id],
        );
      },
    );
    await t.test(
      '30초 무응답이면 같은 구역 동료를 한꺼번에 부르고, 함께 부른 사람이 모두 거절해야 수락자 없음',
      async () => {
        // 다른 사건과 섞이지 않게 따로 떨어진 구역(B동)에서 본다.
        const subject = await user('검사 B동 작업자'),
          first = await user('검사 B동 동료1'),
          second = await user('검사 B동 동료2'),
          busy = await user('검사 B동 고위험');
        for (const who of [subject, first, second, busy]) {
          await db.query(
            "insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'목공','B동')",
            [siteId, who.id],
          );
          await db.query(
            "insert into attendances(user_id,site_id,work_date,checked_in_at,zone) values($1,$2,'2026-10-30',$3,'B동')",
            [who.id, siteId, new Date(clock)],
          );
        }
        await db.query(
          "UPDATE attendances SET high_risk_task='비계', high_risk_started_at=$3 WHERE site_id=$1 AND user_id=$2",
          [siteId, busy.id, new Date(clock)],
        );
        caseId = (
          await ok(subject, '/incidents', 'POST', {
            siteId,
            requestId: randomUUID(),
            source: 'manual_help',
          })
        ).incident.id;
        const people = async () =>
          (await ok(subject, path(''))).incident.recipients
            .map((r) => r.userId)
            .sort();
        assert.deepEqual(await people(), [manager.id]);
        clock += 30000;
        await service.processDue();
        // 세 사람이 같은 때 함께 불린다. 고위험 작업 중인 사람도 울린다(12/10).
        assert.deepEqual(
          await people(),
          [manager.id, first.id, second.id, busy.id].sort(),
        );
        const logged = (
          await db.query(
            "select details from audit_events where entity_id=$1 and type='incident.zone_requested'",
            [caseId],
          )
        ).rows;
        assert.equal(logged.length, 1);
        assert.deepEqual(
          [...logged[0].details.recipientIds].sort(),
          [first.id, second.id, busy.id].sort(),
        );
        // 한 사람이 거절해도 함께 부른 사람이 남아 있으면 계속 기다린다.
        assert.equal(
          (await ok(first, path('/decline'), 'PUT', {})).incident.status,
          'calling',
        );
        assert.equal(
          (await ok(second, path('/decline'), 'PUT', {})).incident.status,
          'calling',
        );
        assert.equal(
          (await ok(busy, path('/decline'), 'PUT', {})).incident.status,
          'unanswered',
        );
        await confirmAtSite(manager);
        await db.query(
          'UPDATE attendances SET checked_out_at=$2 WHERE site_id=$1 AND zone=$3',
          [siteId, new Date(clock), 'B동'],
        );
      },
    );
    await t.test(
      '가장 가까운 동료가 30초 안에 수락하지 않으면 같은 동과 100m 안의 동료를 한꺼번에 부른다',
      async () => {
        const capturedAt = new Date().toISOString();
        clock = Date.parse(capturedAt) + 1000;
        await service.dispatchPending();
        // 다른 시험의 위치와 섞이지 않게 경도 128 근처에 둔다. 위도 0.0001도는 약 11m다.
        const subject = await user('검사 D동 작업자'),
          nearest = await user('검사 D동 가까운 동료'),
          sameFar = await user('검사 D동 먼 동료'),
          otherNear = await user('검사 E동 가까운 동료'),
          otherFar = await user('검사 E동 먼 동료'),
          highRisk = await user('검사 D동 고위험');
        const people = [
          [subject, 'D동 1층', 37],
          [nearest, 'd동 3층', 37.00018],
          [sameFar, 'D동 옥상', 37.0045],
          [otherNear, 'E동 2층', 37.00045],
          [otherFar, 'E동 2층', 37.0027],
          [highRisk, 'D동 2층', 37.0001],
        ];
        for (const [who, area, latitude] of people) {
          await db.query(
            "insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'목공',$3)",
            [siteId, who.id, area],
          );
          const {
            rows: [shift],
          } = await db.query(
            "insert into attendances(user_id,site_id,work_date,checked_in_at,zone) values($1,$2,'2026-10-30',$3,$4) returning id",
            [who.id, siteId, new Date(clock - 60_000), area],
          );
          if (who === subject) continue;
          await ok(who, '/attendances/' + shift.id + '/device-status', 'PUT', {
            state: 'carried',
            observedAt: capturedAt,
            location: {
              latitude,
              longitude: 128,
              accuracyMeters: 5,
              capturedAt,
            },
          });
        }
        await db.query(
          "UPDATE attendances SET high_risk_task='비계', high_risk_started_at=$3 WHERE site_id=$1 AND user_id=$2",
          [siteId, highRisk.id, new Date(clock)],
        );
        caseId = (
          await ok(subject, '/incidents', 'POST', {
            siteId,
            requestId: randomUUID(),
            source: 'manual_help',
            location: {
              latitude: 37,
              longitude: 128,
              accuracyMeters: 5,
              capturedAt,
            },
          })
        ).incident.id;
        const invited = async () =>
          (await ok(subject, path(''))).incident.recipients
            .map((r) => r.userId)
            .sort();
        // 처음에는 가장 가까운 한 명만 부른다. 더 가까워도 고위험 작업 중인 사람에게 혼자 맡기지 않는다.
        assert.deepEqual(await invited(), [nearest.id]);
        clock += 30000;
        await service.processDue();
        // 같은 동은 멀어도, 다른 동은 100m 안이면 함께 부른다. 고위험 작업 중인 사람도 이때 울린다. 다른 동 300m는 부르지 않는다.
        assert.deepEqual(
          await invited(),
          [
            nearest.id,
            manager.id,
            sameFar.id,
            otherNear.id,
            highRisk.id,
          ].sort(),
        );
        const [logged] = (
          await db.query(
            "select details from audit_events where entity_id=$1 and type='incident.zone_requested' and details ? 'recipientIds'",
            [caseId],
          )
        ).rows;
        assert.deepEqual(
          [...logged.details.recipientIds].sort(),
          [sameFar.id, otherNear.id, highRisk.id].sort(),
        );
        assert.equal(logged.details.area, 'building');
        await confirmAtSite(sameFar);
        await db.query(
          'UPDATE attendances SET checked_out_at=$2 WHERE site_id=$1 AND user_id=any($3::uuid[]) AND checked_out_at is null',
          [siteId, new Date(clock), people.map(([who]) => who.id)],
        );
      },
    );
    await t.test(
      '응답 없음 뒤 다시 넘어지면 새 위치 기준으로 100m 안 다른 동 동료도 부른다',
      async () => {
        const first = new Date().toISOString();
        clock = Date.parse(first) + 1000;
        await service.dispatchPending();
        // 경도 129 근처에 둔다. 위도 0.0001도는 약 11m다.
        const subject = await user('검사 F동 작업자'),
          other = await user('검사 G동 동료');
        const shifts = new Map();
        for (const [who, area] of [
          [subject, 'F동 1층'],
          [other, 'G동 1층'],
        ]) {
          await db.query(
            "insert into site_memberships(site_id,user_id,occupation,zone) values ($1,$2,'목공',$3)",
            [siteId, who.id, area],
          );
          const {
            rows: [shift],
          } = await db.query(
            "insert into attendances(user_id,site_id,work_date,checked_in_at,zone) values($1,$2,'2026-10-30',$3,$4) returning id",
            [who.id, siteId, new Date(clock - 60_000), area],
          );
          shifts.set(who, shift.id);
        }
        const place = (latitude, capturedAt) => ({
          latitude,
          longitude: 129,
          accuracyMeters: 5,
          capturedAt,
        });
        await ok(
          other,
          '/attendances/' + shifts.get(other) + '/device-status',
          'PUT',
          {
            state: 'carried',
            observedAt: first,
            location: place(37.0027, first),
          },
        );
        // 동료 폰은 계속 위치를 보낸다. 서버 시계에 맞춰 최근 위치로 바꿔 둔다.
        const fresh = () =>
          db.query(
            'UPDATE shift_devices SET location=$2 WHERE attendance_id=$1',
            [shifts.get(other), place(37.0027, new Date(clock).toISOString())],
          );
        const signal = (latitude) => {
          const at = new Date(clock).toISOString();
          return ok(subject, '/incidents', 'POST', {
            siteId,
            requestId: randomUUID(),
            source: 'abnormal_movement',
            detectedAt: at,
            location: place(latitude, at),
          });
        };
        caseId = (await signal(37)).incident.id;
        const invited = async () =>
          (await ok(subject, path(''))).incident.recipients.map(
            (r) => r.userId,
          );
        for (const wait of [15000, 30000]) {
          clock += wait;
          await fresh();
          await service.processDue();
        }
        // 처음 넘어진 곳에서 다른 동 300m는 부르지 않는다.
        assert.ok(!(await invited()).includes(other.id));
        await ok(manager, path('/decline'), 'PUT', {});
        assert.equal(
          (await ok(subject, path(''))).incident.status,
          'unanswered',
        );
        // 다시 넘어진 곳은 다른 동 동료와 11m. 처음 사건 시각이 아니라 이 충격 기준으로 위치를 본다.
        clock += 60000;
        await fresh();
        assert.equal((await signal(37.0026)).incident.id, caseId);
        for (const wait of [15000, 30000]) {
          clock += wait;
          await fresh();
          await service.processDue();
        }
        assert.ok((await invited()).includes(other.id));
        // 새 위치를 잰 신호 시각은 서버 안에서만 쓰고 앱에는 내보내지 않는다.
        const seen = (await ok(other, path(''))).incident.location;
        assert.equal(seen.latitude, 37.0026);
        assert.equal(seen.signalAt, undefined);
        await confirmAtSite(other);
        await db.query(
          'UPDATE attendances SET checked_out_at=$2 WHERE site_id=$1 AND user_id=any($3::uuid[]) AND checked_out_at is null',
          [siteId, new Date(clock), [subject.id, other.id]],
        );
      },
    );
  },
);
