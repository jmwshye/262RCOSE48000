import { Injectable } from '@nestjs/common';
import { createHash } from 'node:crypto';
import {
  and,
  asc,
  desc,
  eq,
  exists,
  gt,
  gte,
  inArray,
  isNull,
  lte,
  ne,
  notExists,
  or,
  sql,
} from 'drizzle-orm';
import { DatabaseService } from '../database.service.js';
import {
  attendances,
  shiftDevices,
  siteMemberships,
  sites,
  users,
} from '../database/schema.js';
import {
  emergencyDialIntents,
  incidentPushes,
  incidentRecipients,
  incidentRequests,
  incidents,
  notificationPreferences,
  pushDevices,
} from '../database/incident-schema.js';
import { PushSender } from '../notifications/push-sender.js';
import { appendEvent, bindPhoto, siteAccess } from '../records/records.js';
import { IncidentError } from './incident.errors.js';
import { closestCandidate } from './candidate-selection.js';
import { callAreaOf, inBuilding, inCallArea } from './call-area.js';
import type {
  CreateIncidentInput,
  ResolutionInput,
  WorkerReplyInput,
} from './incident.schemas.js';

type Tx = Parameters<Parameters<DatabaseService['db']['transaction']>[0]>[0];
type Call = typeof incidents.$inferSelect;
type Recipient = typeof incidentRecipients.$inferSelect;
type Push = typeof incidentPushes.$inferSelect;
const selfWait = 15_000;
const responderWait = 30_000;
// 수락자 없음이 이어지면 이 간격으로 거절하지 않은 동료를 다시 울리고 반장에게 다시 알린다.
const unansweredRepeat = 60_000;
const verificationWait = 120_000;
// 퇴근을 누르지 않은 근무는 출근 24시간 뒤부터 호출·대응 대상에서 뺀다.
const shiftLimit = 24 * 60 * 60_000;
const shiftStart = (now: Date) => new Date(now.getTime() - shiftLimit);
// Keep server evidence time distinct from when the phone observed an event.
// 폰 시계가 서버와 조금 달라도 기기 기록을 버리지 않는다. 서버 시각보다 늦은 값은 지금으로,
// 기준(출근·호출 요청·사건 시작)보다 이른 값은 기준 시각으로 맞춘다.
function eventTime(value: string | undefined, now: Date, since?: Date) {
  const time = value ? new Date(value) : now;
  if (time > now) return now;
  if (since && time < since) return since;
  return time;
}
// 맞춘 시각이 기기 값과 다르면 기기 값을 기록에 함께 남긴다.
function deviceTime(value: string | undefined, time: Date) {
  return value && new Date(value).getTime() !== time.getTime()
    ? { deviceTime: value }
    : {};
}

@Injectable()
export class IncidentService {
  private stopping = false;
  constructor(
    private readonly database: DatabaseService,
    private readonly sender: PushSender,
  ) {}
  private now() {
    return new Date();
  }

  private async log(
    tx: Tx,
    c: Call,
    type: string,
    actorId: string | null,
    details: Record<string, unknown> = {},
  ) {
    await appendEvent(tx, {
      siteId: c.siteId,
      entityId: c.id,
      subjectId: c.workerId,
      actorId,
      type: 'incident.' + type,
      source: actorId ? 'human' : 'system',
      details,
    });
  }
  private async change(
    tx: Tx,
    c: Call,
    patch: Partial<typeof incidents.$inferInsert>,
  ) {
    const [updated] = await tx
      .update(incidents)
      .set(patch)
      .where(eq(incidents.id, c.id))
      .returning();
    return updated;
  }
  private async locked(tx: Tx, id: string) {
    const [c] = await tx
      .select()
      .from(incidents)
      .where(eq(incidents.id, id))
      .for('no key update');
    if (!c) throw new IncidentError('INCIDENT_NOT_FOUND');
    return c;
  }
  private async recipient(tx: Tx, c: Call, userId: string) {
    const [r] = await tx
      .select()
      .from(incidentRecipients)
      .where(
        and(
          eq(incidentRecipients.incidentId, c.id),
          eq(incidentRecipients.userId, userId),
        ),
      );
    return r;
  }
  private async foreman(tx: Tx, c: Call, userId: string) {
    const [manager] = await tx
      .select({ id: sites.id })
      .from(sites)
      .where(and(eq(sites.id, c.siteId), eq(sites.foremanUserId, userId)));
    return Boolean(manager);
  }
  private async onShift(
    tx: Tx,
    c: Call,
    userId: string,
    now: Date,
    excludeHighRisk = false,
  ) {
    const [shift] = await tx
      .select({ id: attendances.id })
      .from(attendances)
      .innerJoin(
        siteMemberships,
        and(
          eq(siteMemberships.siteId, c.siteId),
          eq(siteMemberships.userId, userId),
        ),
      )
      .where(
        and(
          eq(attendances.siteId, c.siteId),
          eq(attendances.userId, userId),
          lte(attendances.checkedInAt, now),
          gt(attendances.checkedInAt, shiftStart(now)),
          isNull(attendances.checkedOutAt),
          excludeHighRisk ? isNull(attendances.highRiskTask) : undefined,
        ),
      )
      .limit(1);
    return Boolean(shift);
  }
  // 작업 맥락의 buddy.callable. 지금 사건이 나면 이 사람에게 호출이 가는지를
  // 실제 호출과 같은 기준(현장 반장이거나, 퇴근하지 않았고 출근 24시간 안의 근무)으로 본다.
  callable(siteId: string, userId: string, now: Date) {
    const c = { siteId } as Call;
    return this.database.db.transaction(
      async (tx) =>
        (await this.foreman(tx, c, userId)) ||
        (await this.onShift(tx, c, userId, now)),
    );
  }
  private async canView(tx: Tx, c: Call, userId: string) {
    if (c.workerId === userId || (await this.foreman(tx, c, userId))) return;
    const [member] = await tx
      .select({ id: siteMemberships.userId })
      .from(incidentRecipients)
      .innerJoin(
        siteMemberships,
        and(
          eq(siteMemberships.siteId, c.siteId),
          eq(siteMemberships.userId, incidentRecipients.userId),
        ),
      )
      .where(
        and(
          eq(incidentRecipients.incidentId, c.id),
          eq(incidentRecipients.userId, userId),
        ),
      );
    if (!member) throw new IncidentError('INCIDENT_NOT_FOUND');
  }
  private async currentShift(
    tx: Tx,
    siteId: string,
    userId: string,
    now: Date,
  ) {
    const [shift] = await tx
      .select()
      .from(attendances)
      .where(
        and(
          eq(attendances.siteId, siteId),
          eq(attendances.userId, userId),
          lte(attendances.checkedInAt, now),
          isNull(attendances.checkedOutAt),
        ),
      )
      .orderBy(desc(attendances.checkedInAt))
      .limit(1);
    return shift;
  }
  // 퇴근한 뒤 다시 출근해 근무가 바뀌었으면 사건의 근무·구역·안전 동료를 지금 근무로 바꾼다.
  private shiftFields(
    c: Call,
    shift: typeof attendances.$inferSelect | undefined,
  ): Partial<typeof incidents.$inferInsert> {
    if (!shift || shift.id === c.attendanceId) return {};
    return {
      attendanceId: shift.id,
      zone: shift.zone ?? c.zone,
      buddyId: shift.buddyUserId,
    };
  }
  private async contactEligible(tx: Tx, c: Call, userId: string, now: Date) {
    const [ownIncident] = await tx
      .select({ id: incidents.id })
      .from(incidents)
      .where(and(eq(incidents.workerId, userId), isNull(incidents.closedAt)))
      .limit(1);
    if (ownIncident) return false;
    // 고위험 작업 중인 사람도 불렸으면 받을 수 있다(12/10 호출 확대). 다시 울리지 않는 것은 remindUnanswered가 따로 본다.
    return userId === c.foremanId
      ? this.foreman(tx, c, userId)
      : this.onShift(tx, c, userId, now);
  }
  private async view(tx: Tx, c: Call, viewer: string, report = false) {
    const recipients = await tx
      .select({
        userId: incidentRecipients.userId,
        name: users.name,
        role: incidentRecipients.role,
        requestedAt: incidentRecipients.requestedAt,
        sentAt: incidentRecipients.sentAt,
        receivedAt: incidentRecipients.receivedAt,
        openedAt: incidentRecipients.openedAt,
        acceptedAt: incidentRecipients.acceptedAt,
        declinedAt: incidentRecipients.declinedAt,
        delivery: incidentPushes.status,
      })
      .from(incidentRecipients)
      .innerJoin(users, eq(users.id, incidentRecipients.userId))
      .leftJoin(
        incidentPushes,
        and(
          eq(incidentPushes.incidentId, c.id),
          eq(incidentPushes.userId, incidentRecipients.userId),
          eq(incidentPushes.type, 'alert'),
        ),
      )
      .where(eq(incidentRecipients.incidentId, c.id))
      .orderBy(asc(incidentRecipients.requestedAt), asc(users.id));
    const [worker] = await tx
      .select({ id: users.id, name: users.name })
      .from(users)
      .where(eq(users.id, c.workerId));
    const dialIntents = await tx
      .select({
        userId: emergencyDialIntents.userId,
        openedAt: emergencyDialIntents.openedAt,
      })
      .from(emergencyDialIntents)
      .where(eq(emergencyDialIntents.incidentId, c.id))
      .orderBy(asc(emergencyDialIntents.openedAt));
    // Past movements never enter the manager's history or exported incident data.
    const { location, sensorWindow, ...evidence } = c;
    const notices = await tx
      .select({
        userId: incidentPushes.userId,
        type: incidentPushes.type,
        status: incidentPushes.status,
        requestedAt: incidentPushes.requestedAt,
        sentAt: incidentPushes.sentAt,
      })
      .from(incidentPushes)
      .where(
        and(
          eq(incidentPushes.incidentId, c.id),
          ne(incidentPushes.type, 'alert'),
        ),
      )
      .orderBy(asc(incidentPushes.requestedAt));
    const contact = recipients.find((r) => r.userId === viewer);
    // 거절한 동료도 아무도 수락하지 않은 동안은 다시 수락할 수 있으므로 위치를 본다.
    const deciding =
      !report &&
      !c.closedAt &&
      contact &&
      contact.role !== 'foreman' &&
      !c.responderId &&
      (await this.contactEligible(tx, c, viewer, this.now()));
    const managing =
      contact?.role === 'foreman' && (await this.foreman(tx, c, viewer));
    const showPosition =
      !report &&
      !c.closedAt &&
      (viewer === c.workerId ||
        viewer === c.responderId ||
        deciding ||
        managing);
    return {
      ...evidence,
      // 응답 없음의 다음 찾기 시각은 서버 안의 주기라 응답 기한처럼 내보내지 않는다.
      nextCallAt: c.status === 'unanswered' ? null : c.nextCallAt,
      worker,
      recipients,
      dialIntents,
      notices,
      location:
        showPosition && location
          ? {
              latitude: location.latitude,
              longitude: location.longitude,
              accuracyMeters: location.accuracyMeters,
              ...(location.capturedAt
                ? { capturedAt: location.capturedAt }
                : {}),
            }
          : null,
      sensorWindow: !report && viewer === c.workerId ? sensorWindow : null,
    };
  }
  private async notify(
    tx: Tx,
    c: Call,
    userId: string,
    type: Push['type'],
    now: Date,
  ) {
    const insert = tx.insert(incidentPushes).values({
      incidentId: c.id,
      userId,
      type,
      requestedAt: now,
      nextAttemptAt: now,
    });
    if (
      type === 'worker_safe' ||
      type === 'taken' ||
      type === 'verification_overdue' ||
      type === 'observation' ||
      type === 'unanswered'
    ) {
      const freshCycle =
        type === 'worker_safe' || type === 'taken'
          ? undefined
          : c.acceptedAt
            ? sql`${incidentPushes.requestedAt}<${c.acceptedAt}`
            : undefined;
      return insert
        .onConflictDoUpdate({
          target: [
            incidentPushes.incidentId,
            incidentPushes.userId,
            incidentPushes.type,
          ],
          set: {
            requestedAt: now,
            nextAttemptAt: now,
            attempts: 0,
            status: 'queued',
            sentAt: null,
          },
          setWhere: freshCycle,
        })
        .returning({ id: incidentPushes.id });
    }
    return insert.onConflictDoNothing().returning({ id: incidentPushes.id });
  }
  private async invite(
    tx: Tx,
    c: Call,
    userId: string,
    role: Recipient['role'],
    now: Date,
  ) {
    if (userId === c.workerId) return false;
    const inserted = await tx
      .insert(incidentRecipients)
      .values({ incidentId: c.id, userId, role, requestedAt: now })
      .onConflictDoNothing()
      .returning({ id: incidentRecipients.id });
    if (inserted.length) await this.notify(tx, c, userId, 'alert', now);
    return inserted.length > 0;
  }
  private async startCalls(tx: Tx, c: Call, now: Date) {
    const next = await this.change(tx, c, {
      status: 'calling',
      escalatedAt: now,
      nextCallAt: new Date(now.getTime() + responderWait),
    });
    // 응답 없음 뒤 새 충격·도움 요청으로 다시 시작하면 앞서 부른 사람도 다시 부른다.
    // 앞선 거절은 타임라인(incident.declined)에 남아 있다. 처음 부를 때는 바뀌는 것이 없다.
    const earlier = await tx
      .update(incidentRecipients)
      .set({ declinedAt: null, requestedAt: now })
      .where(eq(incidentRecipients.incidentId, c.id))
      .returning({ userId: incidentRecipients.userId });
    if (earlier.length)
      await tx
        .update(incidentPushes)
        .set({
          status: 'queued',
          attempts: 0,
          requestedAt: now,
          nextAttemptAt: now,
        })
        .where(
          and(
            eq(incidentPushes.incidentId, c.id),
            eq(incidentPushes.type, 'alert'),
            inArray(
              incidentPushes.userId,
              earlier.map((r) => r.userId),
            ),
            ne(incidentPushes.status, 'queued'),
          ),
        );
    if (c.location?.capturedAt) {
      const candidates = await this.availableCandidates(tx, c, now);
      // 첫 한 명은 같은 동 안에서만 고른다. 위치 오차로 옆 동 사람이 더 가까워 보일 수 있다.
      // 고위험 작업 중이라고 직접 켠 사람은 혼자 30초를 맡기지 않게 뒤로 미룬다. 그 사람밖에 없으면 그 사람을 부른다.
      // 고위험 여부는 본인이 누른 버튼으로만 안다(12/10). 호출을 넓힐 때는 이 사람들도 함께 울린다.
      const building = candidates.filter((r) => inBuilding(c, r));
      const closest =
        closestCandidate(
          c.location,
          c.createdAt,
          building.filter((r) => !r.highRiskTask),
          now,
        ) ?? closestCandidate(c.location, c.createdAt, building, now);
      if (closest) return this.requestClosest(tx, next, closest.userId, now);
    }
    if (
      c.buddyId &&
      c.buddyId !== c.foremanId &&
      (await this.onShift(tx, c, c.buddyId, now))
    )
      await this.invite(tx, next, c.buddyId, 'buddy', now);
    await this.invite(tx, next, c.foremanId, 'foreman', now);
    await this.log(tx, next, 'contacts_requested', null);
    return next;
  }
  // 호출 구역(call-area.ts)에서 지금 부를 수 있는 사람. 고위험 작업 중인 사람과 다른 사건을 맡은 사람은 뺀다.
  private async availableCandidates(tx: Tx, c: Call, now: Date) {
    const alreadyInvited = tx
      .select({ id: incidentRecipients.id })
      .from(incidentRecipients)
      .where(
        and(
          eq(incidentRecipients.incidentId, c.id),
          eq(incidentRecipients.userId, attendances.userId),
        ),
      );
    const busy = tx
      .select({ id: incidents.id })
      .from(incidents)
      .where(
        and(
          isNull(incidents.closedAt),
          or(
            eq(incidents.responderId, attendances.userId),
            eq(incidents.workerId, attendances.userId),
          ),
        ),
      );
    return tx
      .select({
        userId: attendances.userId,
        zone: attendances.zone,
        location: shiftDevices.location,
        highRiskTask: attendances.highRiskTask,
      })
      .from(attendances)
      .innerJoin(
        siteMemberships,
        and(
          eq(siteMemberships.siteId, c.siteId),
          eq(siteMemberships.userId, attendances.userId),
        ),
      )
      .leftJoin(
        shiftDevices,
        and(
          eq(shiftDevices.attendanceId, attendances.id),
          eq(shiftDevices.state, 'carried'),
        ),
      )
      .where(
        and(
          eq(attendances.siteId, c.siteId),
          lte(attendances.checkedInAt, now),
          gt(attendances.checkedInAt, shiftStart(now)),
          isNull(attendances.checkedOutAt),
          ne(attendances.userId, c.workerId),
          ne(attendances.userId, c.foremanId),
          notExists(alreadyInvited),
          notExists(busy),
        ),
      )
      .orderBy(asc(attendances.checkedInAt), asc(attendances.id))
      .then((rows) => rows.filter((r) => inCallArea(c, r, now)));
  }
  // 처음 부른 사람(가장 가까운 동료, 위치가 없으면 지정 동료·반장)이 30초 안에 수락하지 않거나 거절하면
  // 반장·지정 동료와 호출 구역에서 지금 부를 수 있는 사람을 한꺼번에 부른다. 한 명씩 부르면 마지막 사람까지 몇 분이 걸린다.
  // 그 뒤로는 새로 부를 수 있게 된 사람이 생길 때마다 부른다.
  private async nextCandidate(tx: Tx, c: Call, now: Date) {
    let added = await this.invite(tx, c, c.foremanId, 'foreman', now);
    if (
      c.buddyId &&
      c.buddyId !== c.foremanId &&
      (await this.onShift(tx, c, c.buddyId, now))
    )
      added = (await this.invite(tx, c, c.buddyId, 'buddy', now)) || added;
    const candidates = await this.availableCandidates(tx, c, now);
    if (!candidates.length) {
      // 방금 반장·지정 동료를 처음 불렀으면 그 사람들을 30초 기다린다.
      if (added)
        return this.change(tx, c, {
          status: 'calling',
          nextCallAt: new Date(now.getTime() + responderWait),
        });
      const first = c.status !== 'unanswered';
      if (first) await this.log(tx, c, 'no_responder', null);
      // 응답 없음에서도 새로 대응할 수 있게 된 사람을 30초마다 다시 찾는다.
      const stuck = await this.change(tx, c, {
        status: 'unanswered',
        nextCallAt: new Date(now.getTime() + responderWait),
      });
      // 본인이 쓰러져 있으면 "동료에게 다시 요청"을 누를 사람이 없다. 반장에게 바로 따로 알린다.
      if (first && stuck.workerResponse !== 'okay')
        await this.notify(tx, stuck, stuck.foremanId, 'unanswered', now);
      return stuck;
    }
    for (const { userId } of candidates)
      await this.invite(tx, c, userId, 'zone', now);
    // 한 번에 부른 사람들은 기록 하나로 남긴다. 사람마다 줄이 생기면 타임라인이 같은 줄로 덮인다.
    await this.log(tx, c, 'zone_requested', null, {
      recipientIds: candidates.map((r) => r.userId),
      area: callAreaOf(c.zone),
    });
    return this.change(tx, c, {
      status: 'calling',
      nextCallAt: new Date(now.getTime() + responderWait),
    });
  }
  // 위치가 있으면 처음에는 호출 구역에서 사고 위치와 가장 가까운 한 명만 부른다.
  private async requestClosest(tx: Tx, c: Call, userId: string, now: Date) {
    await this.invite(tx, c, userId, 'zone', now);
    await this.log(tx, c, 'zone_requested', null, {
      recipientId: userId,
      selection: 'distance',
    });
    return this.change(tx, c, {
      status: 'calling',
      nextCallAt: new Date(now.getTime() + responderWait),
    });
  }
  // 응답 없음 사건을 바로 다시 부른다. 거절하지 않은 초대는 다시 알리고, 아직 부르지 않은 사람이 있으면 모두 부른다.
  // 거절한 사람은 다시 부르지 않는다.
  private async callAgain(tx: Tx, c: Call, now: Date) {
    const invited = await tx
      .select({ userId: incidentRecipients.userId })
      .from(incidentRecipients)
      .where(
        and(
          eq(incidentRecipients.incidentId, c.id),
          isNull(incidentRecipients.declinedAt),
        ),
      );
    const next = await this.nextCandidate(tx, c, now);
    const eligible = [];
    for (const r of invited) {
      if (await this.contactEligible(tx, c, r.userId, now))
        eligible.push(r.userId);
    }
    if (!eligible.length)
      return { call: next, found: next.status !== 'unanswered' };
    await tx
      .update(incidentPushes)
      .set({
        status: 'queued',
        attempts: 0,
        requestedAt: now,
        nextAttemptAt: now,
      })
      .where(
        and(
          eq(incidentPushes.incidentId, c.id),
          inArray(incidentPushes.userId, eligible),
          eq(incidentPushes.type, 'alert'),
          // 보낼 때 대응할 수 없어 취소된 알림도 지금 대응할 수 있으면 다시 보낸다.
          inArray(incidentPushes.status, [
            'unavailable',
            'failed',
            'sent',
            'cancelled',
          ]),
        ),
      );
    return {
      call: await this.change(tx, next, {
        status: 'calling',
        nextCallAt: new Date(now.getTime() + responderWait),
      }),
      found: true,
    };
  }
  // 수락자 없음이 1분 이어질 때마다 처음 부른 동료를 다시 울리고 반장에게 다시 알린다.
  // 앞서 거절했어도 다시 울린다. 1분 사이에 갈 수 있게 됐을 수 있고, 아직 아무도 가지 않았다.
  // 본인이 "동료에게 다시 요청"을 누르지 못해도 누가 수락하거나 사건이 끝날 때까지 멈추지 않는다.
  // 반장은 같은 호출 알림 대신 "아무도 수락하지 않았어요"를 받는다. 상태는 응답 없음 그대로 둔다.
  // 고위험 작업 중인 사람(지정 동료 포함)은 처음 호출만 받는다. 1분마다 울리면 높은 곳에서 폰을 보게 된다.
  private async remindUnanswered(tx: Tx, c: Call, now: Date) {
    const [last] = await tx
      .select({ at: incidentPushes.requestedAt })
      .from(incidentPushes)
      .where(
        and(
          eq(incidentPushes.incidentId, c.id),
          eq(incidentPushes.userId, c.foremanId),
          eq(incidentPushes.type, 'unanswered'),
        ),
      );
    if (last && now.getTime() - last.at.getTime() < unansweredRepeat) return;
    const invited = await tx
      .select({ userId: incidentRecipients.userId })
      .from(incidentRecipients)
      .where(
        and(
          eq(incidentRecipients.incidentId, c.id),
          ne(incidentRecipients.userId, c.foremanId),
        ),
      );
    const eligible = [];
    for (const r of invited)
      if (
        (await this.contactEligible(tx, c, r.userId, now)) &&
        (await this.onShift(tx, c, r.userId, now, true))
      )
        eligible.push(r.userId);
    if (eligible.length)
      await tx
        .update(incidentPushes)
        .set({
          status: 'queued',
          attempts: 0,
          requestedAt: now,
          nextAttemptAt: now,
        })
        .where(
          and(
            eq(incidentPushes.incidentId, c.id),
            inArray(incidentPushes.userId, eligible),
            eq(incidentPushes.type, 'alert'),
            ne(incidentPushes.status, 'queued'),
          ),
        );
    await this.notify(tx, c, c.foremanId, 'unanswered', now);
    await this.log(tx, c, 'unanswered_reminded', null, {
      recipients: eligible.length,
    });
  }
  // 호출·대응 중 새 도움 요청·충격이 오면 거절하지 않은 호출 대상에게 다시 알린다.
  // 대응자가 정해졌으면 다른 동료 알림은 보낼 때 취소되므로 반장에게만 다시 알린다.
  private async ringAgain(tx: Tx, c: Call, now: Date) {
    const invited = await tx
      .select({ userId: incidentRecipients.userId })
      .from(incidentRecipients)
      .where(
        and(
          eq(incidentRecipients.incidentId, c.id),
          isNull(incidentRecipients.declinedAt),
        ),
      );
    const targets = invited
      .map((r) => r.userId)
      .filter((id) => !c.responderId || id === c.foremanId);
    if (!targets.length) return;
    await tx
      .update(incidentPushes)
      .set({
        status: 'queued',
        attempts: 0,
        requestedAt: now,
        nextAttemptAt: now,
      })
      .where(
        and(
          eq(incidentPushes.incidentId, c.id),
          eq(incidentPushes.type, 'alert'),
          inArray(incidentPushes.userId, targets),
        ),
      );
  }
  private async advance(tx: Tx, c: Call, now: Date) {
    if (
      !c.closedAt &&
      c.responderId &&
      !(await this.contactEligible(tx, c, c.responderId, now))
    ) {
      const previous = c.responderId;
      await tx
        .update(incidentRecipients)
        .set({ declinedAt: now })
        .where(
          and(
            eq(incidentRecipients.incidentId, c.id),
            eq(incidentRecipients.userId, previous),
          ),
        );
      await this.log(tx, c, 'responder_unavailable', null, {
        recipientId: previous,
      });
      const released = await this.change(tx, c, {
        status: 'calling',
        responderId: null,
        acceptedAt: null,
        arrivedAt: null,
        observation: null,
        observedAt: null,
      });
      // Earlier invites (including the foreman) are still valid until explicitly declined.
      const remaining = await tx
        .select({ id: incidentRecipients.userId })
        .from(incidentRecipients)
        .where(
          and(
            eq(incidentRecipients.incidentId, c.id),
            isNull(incidentRecipients.declinedAt),
          ),
        );
      if (remaining.length)
        await tx
          .update(incidentPushes)
          .set({
            status: 'queued',
            attempts: 0,
            requestedAt: now,
            nextAttemptAt: now,
          })
          .where(
            and(
              eq(incidentPushes.incidentId, c.id),
              eq(incidentPushes.type, 'alert'),
              inArray(
                incidentPushes.userId,
                remaining.map((r) => r.id),
              ),
            ),
          );
      return this.nextCandidate(tx, released, now);
    }
    if (
      c.status === 'awaiting_worker' &&
      c.workerDueAt &&
      c.workerDueAt <= now
    ) {
      await this.log(tx, c, 'worker_unanswered', null);
      return this.startCalls(tx, c, now);
    }
    if (c.status === 'calling' && c.nextCallAt && c.nextCallAt <= now) {
      await this.log(tx, c, 'response_delayed', null);
      return this.nextCandidate(tx, c, now);
    }
    if (c.status === 'unanswered' && c.nextCallAt && c.nextCallAt <= now) {
      // 당사자가 괜찮다고 답했거나 퇴근했으면 더 찾지 않는다. 남은 사건은 반장이 확인하고 닫는다.
      // 다시 도움을 요청하거나 새 충격이 오면 처음처럼 다시 부른다.
      if (
        c.workerResponse === 'okay' ||
        !(await this.onShift(tx, c, c.workerId, now))
      )
        return this.change(tx, c, { nextCallAt: null });
      const next = await this.nextCandidate(tx, c, now);
      if (next.status === 'unanswered')
        await this.remindUnanswered(tx, next, now);
      return next;
    }
    if (
      (c.status === 'responding' || c.status === 'arrived') &&
      !c.observedAt &&
      c.acceptedAt &&
      now.getTime() - c.acceptedAt.getTime() >= verificationWait
    ) {
      const inserted = await this.notify(
        tx,
        c,
        c.foremanId,
        'verification_overdue',
        now,
      );
      if (inserted.length) await this.log(tx, c, 'verification_overdue', null);
    }
    return c;
  }
  async open(tx: Tx, userId: string, input: CreateIncidentInput) {
    const now = this.now();
    await tx
      .select({ id: users.id })
      .from(users)
      .where(eq(users.id, userId))
      .for('no key update');
    const values = [
      input.siteId,
      input.source,
      input.peakG ?? null,
      input.sensorWindow ?? null,
      input.location ?? null,
    ];
    const hash = (parts: unknown[]) =>
      createHash('sha256').update(JSON.stringify(parts)).digest('hex');
    const legacyFingerprint = hash(values);
    const fingerprint =
      input.detectedAt || input.attendanceId
        ? hash([
            ...values,
            input.detectedAt ?? null,
            input.attendanceId ?? null,
          ])
        : legacyFingerprint;
    const [prior] = await tx
      .select()
      .from(incidentRequests)
      .where(
        and(
          eq(incidentRequests.workerId, userId),
          eq(incidentRequests.requestId, input.requestId),
        ),
      );
    if (prior) {
      if (
        prior.fingerprint !== fingerprint &&
        prior.fingerprint !== legacyFingerprint
      )
        throw new IncidentError('REQUEST_ID_CONFLICT');
      return {
        created: false,
        incident: await this.view(
          tx,
          await this.locked(tx, prior.incidentId),
          userId,
        ),
      };
    }
    const [site] = await tx
      .select({
        id: sites.id,
        foremanId: sites.foremanUserId,
        member: siteMemberships.userId,
        zone: siteMemberships.zone,
      })
      .from(sites)
      .leftJoin(
        siteMemberships,
        and(
          eq(siteMemberships.siteId, sites.id),
          eq(siteMemberships.userId, userId),
        ),
      )
      .where(eq(sites.id, input.siteId));
    if (!site || (!site.member && site.foremanId !== userId))
      throw new IncidentError('SITE_NOT_FOUND');
    await tx.execute(
      sql`select pg_advisory_xact_lock(hashtextextended('incident-accept:' || ${userId}::text,0))`,
    );
    let [c] = await tx
      .select()
      .from(incidents)
      .where(and(eq(incidents.workerId, userId), isNull(incidents.closedAt)))
      .for('no key update');
    if (c && c.siteId !== site.id)
      throw new IncidentError('INCIDENT_STATE_CONFLICT');
    const created = !c;
    const shift = await this.currentShift(tx, site.id, userId, now);
    if (!c) {
      if (!shift && input.source === 'abnormal_movement')
        throw new IncidentError('SHIFT_REQUIRED');
      const manual = input.source === 'manual_help';
      const detected = manual
        ? now
        : eventTime(input.detectedAt, now, shift?.checkedInAt);
      if (input.attendanceId && input.attendanceId !== shift?.id)
        throw new IncidentError('SHIFT_REQUIRED');
      [c] = await tx
        .insert(incidents)
        .values({
          workerId: userId,
          siteId: site.id,
          foremanId: site.foremanId,
          buddyId: shift?.buddyUserId ?? null,
          zone: shift?.zone ?? site.zone ?? '',
          attendanceId: shift?.id ?? null,
          source: input.source,
          status: 'awaiting_worker',
          createdAt: detected,
          workerDueAt: manual ? null : new Date(detected.getTime() + selfWait),
          workerResponse: manual ? 'help_needed' : null,
          workerRespondedAt: manual ? now : null,
          location:
            now.getTime() - detected.getTime() <= 120_000
              ? input.location
              : undefined,
          peakG: input.peakG,
          sensorWindow: input.sensorWindow,
        })
        .returning();
      await this.log(
        tx,
        c,
        manual ? 'help_requested' : 'signal_detected',
        manual ? userId : null,
        {
          ...(input.peakG === undefined ? {} : { peakG: input.peakG }),
          ...(input.detectedAt ? { detectedAt: detected.toISOString() } : {}),
          ...deviceTime(input.detectedAt, detected),
        },
      );
      c = manual
        ? await this.startCalls(tx, c, now)
        : await this.advance(tx, c, now);
    } else if (
      input.source === 'manual_help' &&
      c.status === 'awaiting_worker'
    ) {
      c = await this.change(tx, c, {
        workerResponse: 'help_needed',
        workerRespondedAt: now,
      });
      await this.log(tx, c, 'help_requested', userId);
      c = await this.startCalls(tx, c, now);
    } else if (c.status !== 'awaiting_worker') {
      // 응답 없음 사건에 온 새 도움 요청·충격은 새 상황으로 본다. 지금 근무·위치·더 큰 충격으로 바꾸고,
      // 도움 요청은 바로, 충격은 15초 본인 확인 뒤 앞서 부른 사람까지 다시 부른다.
      // 호출·대응 중에 온 것도 기록하고 위치·충격을 바꾼 뒤 부른 사람에게 다시 알린다.
      const manual = input.source === 'manual_help';
      const again = c.status === 'unanswered';
      const detected = manual
        ? now
        : eventTime(input.detectedAt, now, shift?.checkedInAt);
      const patch: Partial<typeof incidents.$inferInsert> = {
        ...(again ? this.shiftFields(c, shift) : {}),
        ...(manual
          ? { workerResponse: 'help_needed', workerRespondedAt: now }
          : again
            ? {
                status: 'awaiting_worker',
                workerDueAt: new Date(detected.getTime() + selfWait),
                workerResponse: null,
                workerRespondedAt: null,
                nextCallAt: null,
              }
            : // 괜찮다고 답한 뒤 새 충격이 오면 앞선 응답은 지운다.
              c.workerResponse === 'okay'
              ? { workerResponse: null, workerRespondedAt: null }
              : {}),
      };
      // 새 위치는 이 신호 시각을 함께 남겨, 처음 사건 시각이 아니라 이 신호 기준으로 가까운 사람을 찾는다.
      if (input.location && now.getTime() - detected.getTime() <= 120_000)
        patch.location = {
          ...input.location,
          signalAt: detected.toISOString(),
        };
      if (
        input.peakG !== undefined &&
        (c.peakG === null || input.peakG > c.peakG)
      )
        patch.peakG = input.peakG;
      if (Object.keys(patch).length) c = await this.change(tx, c, patch);
      await this.log(
        tx,
        c,
        manual ? 'help_requested' : 'signal_detected',
        manual ? userId : null,
        {
          ...(input.peakG === undefined ? {} : { peakG: input.peakG }),
          ...(input.detectedAt ? { detectedAt: detected.toISOString() } : {}),
          ...deviceTime(input.detectedAt, detected),
        },
      );
      if (!again) await this.ringAgain(tx, c, now);
      else
        c = manual
          ? await this.startCalls(tx, c, now)
          : await this.advance(tx, c, now);
    }
    const stored = await tx
      .insert(incidentRequests)
      .values({
        workerId: userId,
        requestId: input.requestId,
        incidentId: c.id,
        fingerprint,
      })
      .onConflictDoNothing()
      .returning({ id: incidentRequests.incidentId });
    if (!stored.length) throw new IncidentError('REQUEST_ID_CONFLICT');
    return { created, incident: await this.view(tx, c, userId) };
  }
  async create(userId: string, input: CreateIncidentInput) {
    return this.database.db.transaction((tx) => this.open(tx, userId, input));
  }
  async detail(userId: string, id: string) {
    return this.database.db.transaction(async (tx) => {
      let c = await this.locked(tx, id);
      await this.canView(tx, c, userId);
      c = await this.advance(tx, c, this.now());
      return { incident: await this.view(tx, c, userId) };
    });
  }
  async reportDetail(
    siteId: string,
    id: string,
    viewerId: string,
    snapshot?: Tx,
  ) {
    const read = async (tx: Tx) => {
      const [c] = await tx.select().from(incidents).where(eq(incidents.id, id));
      if (
        !c ||
        c.siteId !== siteId ||
        (viewerId !== c.workerId && !(await this.foreman(tx, c, viewerId)))
      )
        throw new IncidentError('INCIDENT_NOT_FOUND');
      return { incident: await this.view(tx, c, viewerId, true) };
    };
    return snapshot
      ? read(snapshot)
      : this.database.db.transaction(read, {
          isolationLevel: 'repeatable read',
          accessMode: 'read only',
        });
  }
  async active(userId: string, siteId?: string) {
    const db = this.database.db;
    const managed = db
      .select({ id: sites.id })
      .from(sites)
      .where(
        and(eq(sites.id, incidents.siteId), eq(sites.foremanUserId, userId)),
      );
    const contacted = db
      .select({ id: incidentRecipients.id })
      .from(incidentRecipients)
      .innerJoin(
        siteMemberships,
        and(
          eq(siteMemberships.siteId, incidents.siteId),
          eq(siteMemberships.userId, userId),
        ),
      )
      .where(
        and(
          eq(incidentRecipients.incidentId, incidents.id),
          eq(incidentRecipients.userId, userId),
        ),
      );
    const rows = await db
      .select({ id: incidents.id })
      .from(incidents)
      .where(
        and(
          siteId ? eq(incidents.siteId, siteId) : undefined,
          isNull(incidents.closedAt),
          or(
            eq(incidents.workerId, userId),
            exists(managed),
            exists(contacted),
          ),
        ),
      )
      .orderBy(desc(incidents.createdAt))
      .limit(100);
    const visible = [];
    for (const row of rows) {
      const { incident } = await this.detail(userId, row.id);
      if (!incident.closedAt) visible.push(incident);
    }
    return { incidents: visible };
  }
  // All actions lock the same incident first. A simultaneous accept or expiry sees one transition.
  private async action(
    userId: string,
    id: string,
    act: (tx: Tx, c: Call, now: Date) => Promise<Call>,
  ) {
    return this.database.db.transaction(async (tx) => {
      const original = await this.locked(tx, id);
      await this.canView(tx, original, userId);
      const now = this.now();
      const current = await this.advance(tx, original, now);
      return {
        incident: await this.view(tx, await act(tx, current, now), userId),
      };
    });
  }
  private async cancelQueuedAlerts(tx: Tx, c: Call) {
    await tx
      .update(incidentPushes)
      .set({ status: 'cancelled' })
      .where(
        and(
          eq(incidentPushes.incidentId, c.id),
          eq(incidentPushes.type, 'alert'),
          eq(incidentPushes.status, 'queued'),
        ),
      );
  }
  private async updateContacts(
    tx: Tx,
    c: Call,
    userId: string,
    type: 'worker_safe' | 'closed',
    now: Date,
  ) {
    const contacts = await tx
      .select({ userId: incidentRecipients.userId })
      .from(incidentRecipients)
      .where(eq(incidentRecipients.incidentId, c.id));
    const people = new Set([
      c.workerId,
      ...contacts.map((person) => person.userId),
    ]);
    for (const person of people)
      if (person !== userId) await this.notify(tx, c, person, type, now);
  }
  workerReply(
    userId: string,
    id: string,
    { requestId, response }: WorkerReplyInput,
  ) {
    return this.action(userId, id, async (tx, c, now) => {
      if (c.workerId !== userId)
        throw new IncidentError('INCIDENT_ACTION_FORBIDDEN');
      // A late retry of an older button press must never overwrite a newer response.
      const fingerprint = 'worker-response:' + id + ':' + response;
      const claimed = await tx
        .insert(incidentRequests)
        .values({
          workerId: userId,
          requestId,
          incidentId: id,
          fingerprint,
        })
        .onConflictDoNothing()
        .returning({ id: incidentRequests.incidentId });
      if (!claimed.length) {
        const [prior] = await tx
          .select({ fingerprint: incidentRequests.fingerprint })
          .from(incidentRequests)
          .where(
            and(
              eq(incidentRequests.workerId, userId),
              eq(incidentRequests.requestId, requestId),
            ),
          );
        if (prior?.fingerprint !== fingerprint)
          throw new IncidentError('REQUEST_ID_CONFLICT');
        return c;
      }
      // 응답 없음일 때 다시 누른 도움 요청은 같은 응답이어도 다시 부르고,
      // 호출·대응 중이면 부른 사람에게 다시 알린다.
      const askAgain = response === 'help_needed' && c.status === 'unanswered';
      const ring =
        response === 'help_needed' &&
        ['calling', 'responding', 'arrived'].includes(c.status);
      if (c.workerResponse === response && !askAgain && !ring) return c;
      if (c.closedAt) throw new IncidentError('INCIDENT_STATE_CONFLICT');
      // POST /incidents의 도움 요청과 같이 새 상황으로 보고, 근무가 바뀌었으면 지금 근무로 바꾼다.
      const shift = askAgain
        ? await this.currentShift(tx, c.siteId, userId, now)
        : undefined;
      let updated = await this.change(tx, c, {
        ...this.shiftFields(c, shift),
        workerResponse: response,
        workerRespondedAt: now,
      });
      await this.log(
        tx,
        updated,
        response === 'okay' ? 'worker_safe' : 'help_requested',
        userId,
      );
      if (askAgain) return this.startCalls(tx, updated, now);
      if (ring) await this.ringAgain(tx, updated, now);
      if (response === 'help_needed')
        return c.status === 'awaiting_worker'
          ? this.startCalls(tx, updated, now)
          : updated;
      if (c.status !== 'awaiting_worker') {
        await this.updateContacts(tx, c, userId, 'worker_safe', now);
        return updated;
      }
      updated = await this.change(tx, updated, {
        status: 'closed',
        resolution: 'worker_confirmed_okay',
        closedAt: now,
        nextCallAt: null,
      });
      await this.cancelQueuedAlerts(tx, c);
      await this.updateContacts(tx, c, userId, 'worker_safe', now);
      return updated;
    });
  }
  receipt(
    userId: string,
    id: string,
    {
      stage,
      occurredAt,
    }: { stage: 'received' | 'opened'; occurredAt?: string },
  ) {
    return this.action(userId, id, async (tx, c, now) => {
      const r = await this.recipient(tx, c, userId);
      if (!r) throw new IncidentError('INCIDENT_ACTION_FORBIDDEN');
      const key = stage === 'received' ? 'receivedAt' : 'openedAt';
      if (!r[key]) {
        const at = eventTime(occurredAt, now, r.requestedAt);
        await tx
          .update(incidentRecipients)
          .set({ [key]: at })
          .where(eq(incidentRecipients.id, r.id));
        await this.log(tx, c, stage, stage === 'received' ? null : userId, {
          recipientId: userId,
          occurredAt: at.toISOString(),
          ...deviceTime(occurredAt, at),
        });
      }
      return c;
    });
  }
  answerCall(userId: string, id: string, accept: boolean) {
    return this.action(userId, id, async (tx, c, now) => {
      const r = await this.recipient(tx, c, userId);
      if (!r || userId === c.workerId)
        throw new IncidentError('INCIDENT_ACTION_FORBIDDEN');
      if ((accept && c.responderId === userId) || (!accept && r.declinedAt))
        return c;
      // 거절했어도 아직 아무도 수락하지 않았으면 나중에 수락할 수 있다.
      // 그 사이 사정이 바뀌어 갈 수 있게 된 사람(수락자 없음 알림을 받은 반장 등)을 막지 않는다.
      if (!['calling', 'unanswered'].includes(c.status))
        throw new IncidentError('INCIDENT_STATE_CONFLICT');
      if (!accept) {
        await tx
          .update(incidentRecipients)
          .set({ declinedAt: now })
          .where(eq(incidentRecipients.id, r.id));
        await tx
          .update(incidentPushes)
          .set({ status: 'cancelled' })
          .where(
            and(
              eq(incidentPushes.incidentId, id),
              eq(incidentPushes.userId, userId),
              eq(incidentPushes.type, 'alert'),
              eq(incidentPushes.status, 'queued'),
            ),
          );
        await this.log(tx, c, 'declined', userId);
        // An earlier recipient may decline after the next worker has already been invited.
        // 같은 때 함께 부른 사람(같은 구역 동료들)이 아직 답하지 않았으면 그 사람들을 기다린다.
        const [waiting] = await tx
          .select({ id: incidentRecipients.id })
          .from(incidentRecipients)
          .where(
            and(
              eq(incidentRecipients.incidentId, id),
              ne(incidentRecipients.role, 'foreman'),
              ne(incidentRecipients.userId, userId),
              isNull(incidentRecipients.declinedAt),
              r.role === 'foreman'
                ? undefined
                : gte(incidentRecipients.requestedAt, r.requestedAt),
            ),
          )
          .limit(1);
        return waiting ? c : this.nextCandidate(tx, c, now);
      }
      await tx.execute(
        sql`select pg_advisory_xact_lock(hashtextextended('incident-accept:' || ${userId}::text,0))`,
      );
      const [busy] = await tx
        .select({ id: incidents.id })
        .from(incidents)
        .where(
          and(
            isNull(incidents.closedAt),
            or(
              eq(incidents.responderId, userId),
              eq(incidents.workerId, userId),
            ),
          ),
        )
        .limit(1);
      if (busy) throw new IncidentError('INCIDENT_STATE_CONFLICT');
      if (!(await this.contactEligible(tx, c, userId, now)))
        throw new IncidentError('INCIDENT_STATE_CONFLICT');
      // 앞선 거절은 타임라인(incident.declined)에 남는다. 초대 기록에는 지금의 답(수락)만 둔다.
      await tx
        .update(incidentRecipients)
        .set({ acceptedAt: now, declinedAt: null })
        .where(eq(incidentRecipients.id, r.id));
      const updated = await this.change(tx, c, {
        status: 'responding',
        responderId: userId,
        acceptedAt: now,
        nextCallAt: null,
      });
      // The manager's original notification still needs to go out.
      await tx
        .update(incidentPushes)
        .set({ status: 'cancelled' })
        .where(
          and(
            eq(incidentPushes.incidentId, id),
            ne(incidentPushes.userId, c.foremanId),
            eq(incidentPushes.type, 'alert'),
            eq(incidentPushes.status, 'queued'),
          ),
        );
      await this.log(tx, c, 'accepted', userId, {
        role: r.role,
        responseSeconds: Math.max(
          0,
          Math.floor((now.getTime() - r.requestedAt.getTime()) / 1000),
        ),
      });
      // 함께 불린 사람이 폰을 꺼내 앱을 열지 않아도 누가 가는지 알게 한다. 앱은 소리 없이 호출 알림을 바꾼다.
      // 이미 거절한 사람에게는 보내지 않는다.
      const others = await tx
        .select({ userId: incidentRecipients.userId })
        .from(incidentRecipients)
        .where(
          and(
            eq(incidentRecipients.incidentId, id),
            ne(incidentRecipients.userId, userId),
            isNull(incidentRecipients.declinedAt),
          ),
        );
      for (const other of others)
        await this.notify(tx, updated, other.userId, 'taken', now);
      return updated;
    });
  }
  arrive(userId: string, id: string) {
    return this.action(userId, id, async (tx, c, now) => {
      if (c.responderId !== userId)
        throw new IncidentError('INCIDENT_ACTION_FORBIDDEN');
      if (c.arrivedAt) return c;
      if (c.status !== 'responding')
        throw new IncidentError('INCIDENT_STATE_CONFLICT');
      await this.log(tx, c, 'arrived', userId);
      return this.change(tx, c, { status: 'arrived', arrivedAt: now });
    });
  }
  observe(
    userId: string,
    id: string,
    condition: NonNullable<Call['observation']>,
  ) {
    return this.action(userId, id, async (tx, c, now) => {
      if (c.responderId !== userId)
        throw new IncidentError('INCIDENT_ACTION_FORBIDDEN');
      if (c.observation === condition) return c;
      if (c.status !== 'arrived' || c.observation)
        throw new IncidentError('INCIDENT_STATE_CONFLICT');
      const updated = await this.change(tx, c, {
        observation: condition,
        observedAt: now,
      });
      await this.log(tx, c, 'observation', userId, { condition });
      if (userId !== c.foremanId)
        await this.notify(tx, c, c.foremanId, 'observation', now);
      return updated;
    });
  }
  dial(
    userId: string,
    id: string,
    { requestId, openedAt }: { requestId: string; openedAt?: string },
  ) {
    return this.action(userId, id, async (tx, c, now) => {
      const [prior] = await tx
        .select({ id: emergencyDialIntents.id })
        .from(emergencyDialIntents)
        .where(
          and(
            eq(emergencyDialIntents.requestId, requestId),
            eq(emergencyDialIntents.userId, userId),
            eq(emergencyDialIntents.incidentId, id),
          ),
        );
      if (prior) return c;
      const opened = eventTime(openedAt, now, c.createdAt);
      if (c.closedAt && (!openedAt || opened > c.closedAt))
        throw new IncidentError('INCIDENT_STATE_CONFLICT');
      const inserted = await tx
        .insert(emergencyDialIntents)
        .values({
          incidentId: id,
          siteId: c.siteId,
          userId,
          requestId,
          openedAt: opened,
        })
        .onConflictDoNothing()
        .returning({ id: emergencyDialIntents.id });
      if (!inserted.length) throw new IncidentError('REQUEST_ID_CONFLICT');
      await this.log(tx, c, 'dialer_opened', userId, {
        openedAt: opened.toISOString(),
        ...deviceTime(openedAt, opened),
      });
      return c;
    });
  }
  siteDial(
    siteId: string,
    userId: string,
    { requestId, openedAt }: { requestId: string; openedAt?: string },
  ) {
    return this.database.db.transaction(async (tx) => {
      await siteAccess(tx, siteId, userId);
      const [entry] = await tx
        .insert(emergencyDialIntents)
        .values({
          siteId,
          userId,
          requestId,
          openedAt: eventTime(openedAt, this.now()),
        })
        .onConflictDoNothing()
        .returning();
      if (entry) {
        await appendEvent(tx, {
          siteId,
          actorId: userId,
          subjectId: userId,
          entityId: entry.id,
          type: 'incident.dialer_opened',
          details: {
            openedAt: entry.openedAt.toISOString(),
            ...deviceTime(openedAt, entry.openedAt),
          },
          source: 'human',
        });
        return { id: entry.id, openedAt: entry.openedAt };
      }
      const [prior] = await tx
        .select()
        .from(emergencyDialIntents)
        .where(
          and(
            eq(emergencyDialIntents.siteId, siteId),
            eq(emergencyDialIntents.userId, userId),
            eq(emergencyDialIntents.requestId, requestId),
          ),
        );
      if (!prior || prior.incidentId)
        throw new IncidentError('REQUEST_ID_CONFLICT');
      return { id: prior.id, openedAt: prior.openedAt };
    });
  }
  close(userId: string, id: string, input: ResolutionInput) {
    return this.action(userId, id, async (tx, c, now) => {
      const responder = c.responderId === userId;
      // 수락자 없이 멈춘 사건은 현장 반장이 직접 확인한 결과로 닫는다.
      const manager = !responder && (await this.foreman(tx, c, userId));
      if (!responder && !manager)
        throw new IncidentError('INCIDENT_ACTION_FORBIDDEN');
      if (
        c.closedAt &&
        c.resolution === input.reason &&
        c.photoId === (input.photoId ?? null)
      )
        return c;
      if (manager) {
        // 도착 기록이 없어 현장 사진을 확인할 기준이 없다.
        if (c.status !== 'unanswered' || input.photoId)
          throw new IncidentError('INCIDENT_STATE_CONFLICT');
        const updated = await this.change(tx, c, {
          status: 'closed',
          resolution: input.reason,
          closedAt: now,
          nextCallAt: null,
        });
        await this.log(tx, c, 'closed', userId, {
          reason: input.reason,
          photoId: null,
          withoutResponder: true,
        });
        await this.cancelQueuedAlerts(tx, c);
        await this.updateContacts(tx, c, userId, 'closed', now);
        return updated;
      }
      if (c.status !== 'arrived' || !c.arrivedAt || !c.observedAt)
        throw new IncidentError('INCIDENT_STATE_CONFLICT');
      if (input.photoId)
        await bindPhoto(tx, {
          photoId: input.photoId,
          siteId: c.siteId,
          ownerId: userId,
          purpose: 'incident_scene',
          notBefore: c.arrivedAt,
          entityId: id,
          viewerIds: [c.workerId, userId],
        });
      const updated = await this.change(tx, c, {
        status: 'closed',
        resolution: input.reason,
        closedAt: now,
        photoId: input.photoId ?? null,
      });
      await this.log(tx, c, 'closed', userId, {
        reason: input.reason,
        photoId: input.photoId ?? null,
      });
      await this.cancelQueuedAlerts(tx, c);
      await this.updateContacts(tx, c, userId, 'closed', now);
      return updated;
    });
  }
  retry(userId: string, id: string) {
    return this.action(userId, id, async (tx, c, now) => {
      if (c.workerId !== userId && !(await this.foreman(tx, c, userId)))
        throw new IncidentError('INCIDENT_ACTION_FORBIDDEN');
      if (c.status === 'calling') return c;
      if (c.status !== 'unanswered')
        throw new IncidentError('INCIDENT_STATE_CONFLICT');
      // 새 사람만 찾아 성공해도 누가 다시 요청했는지 남긴다. 찾지 못하면 기록째 되돌린다.
      await this.log(tx, c, 'retry', userId);
      const { call, found } = await this.callAgain(tx, c, now);
      if (!found) throw new IncidentError('NO_RESPONDER_AVAILABLE');
      return call;
    });
  }
  async processDue() {
    const db = this.database.db,
      now = this.now();
    const due = await db
      .select({ id: incidents.id })
      .from(incidents)
      .where(
        or(
          and(
            eq(incidents.status, 'awaiting_worker'),
            lte(incidents.workerDueAt, now),
          ),
          and(
            inArray(incidents.status, ['calling', 'unanswered']),
            lte(incidents.nextCallAt, now),
          ),
          and(
            inArray(incidents.status, ['responding', 'arrived']),
            sql`(
            exists (select 1 from incidents own where own.worker_id = ${incidents.responderId} and own.closed_at is null)
            or (not exists (select 1 from sites s where s.id = ${incidents.siteId} and s.foreman_user_id = ${incidents.responderId})
                and not exists (select 1 from attendances a join site_memberships m on m.site_id=a.site_id and m.user_id=a.user_id
                   where a.site_id=${incidents.siteId} and a.user_id=${incidents.responderId} and a.checked_out_at is null and a.checked_in_at > ${shiftStart(now).toISOString()}::timestamptz and (a.user_id=${incidents.buddyId} or a.high_risk_task is null)))
          )`,
          ),
          and(
            inArray(incidents.status, ['responding', 'arrived']),
            isNull(incidents.observedAt),
            lte(
              incidents.acceptedAt,
              new Date(now.getTime() - verificationWait),
            ),
            notExists(
              db
                .select({ id: incidentPushes.id })
                .from(incidentPushes)
                .where(
                  and(
                    eq(incidentPushes.incidentId, incidents.id),
                    eq(incidentPushes.type, 'verification_overdue'),
                    sql`${incidentPushes.requestedAt} >= ${incidents.acceptedAt}`,
                  ),
                ),
            ),
          ),
        ),
      )
      .orderBy(asc(incidents.createdAt))
      .limit(100);
    for (const { id } of due)
      await db.transaction(async (tx) => {
        const [c] = await tx
          .select()
          .from(incidents)
          .where(eq(incidents.id, id))
          .for('no key update', { skipLocked: true });
        if (c) await this.advance(tx, c, this.now());
      });
  }
  async dispatchPending() {
    if (this.stopping) return;
    const pending = await this.database.db
      .select({ id: incidentPushes.id, incidentId: incidentPushes.incidentId })
      .from(incidentPushes)
      .where(
        and(
          eq(incidentPushes.status, 'queued'),
          lte(incidentPushes.nextAttemptAt, this.now()),
        ),
      )
      .orderBy(asc(incidentPushes.nextAttemptAt), asc(incidentPushes.id))
      .limit(8);
    await Promise.all(pending.map((job) => this.dispatch(job)));
  }
  private async dispatch(job: { id: string; incidentId: string }) {
    if (this.stopping) return;
    await this.database.db.transaction(async (tx) => {
      const [c] = await tx
        .select()
        .from(incidents)
        .where(eq(incidents.id, job.incidentId))
        .for('share', { skipLocked: true });
      if (!c) return;
      const [p] = await tx
        .select()
        .from(incidentPushes)
        .where(eq(incidentPushes.id, job.id))
        .for('update', { skipLocked: true });
      const now = this.now();
      if (!p || p.status !== 'queued' || p.nextAttemptAt > now) return;
      let status: Push['status'] = 'failed';
      const attempts = p.attempts + 1;
      // Escalation adds another candidate. The original invite remains actionable.
      const ttl =
        p.type === 'alert'
          ? responderWait
          : p.requestedAt.getTime() + 60_000 - now.getTime();
      if (p.type === 'verification_overdue' && (c.observedAt || c.closedAt))
        status = 'cancelled';
      else if (
        p.type === 'unanswered' &&
        (c.status !== 'unanswered' || c.workerResponse === 'okay')
      )
        status = 'cancelled';
      else if (p.type === 'worker_safe' && c.workerResponse !== 'okay')
        status = 'cancelled';
      else if (p.type === 'taken' && (c.closedAt || !c.responderId))
        status = 'cancelled';
      else if (
        p.type === 'alert' &&
        (c.closedAt ||
          (c.responderId && p.userId !== c.foremanId) ||
          !(await this.contactEligible(tx, c, p.userId, now)))
      )
        status = 'cancelled';
      else if (ttl <= 0) status = 'unavailable';
      else {
        const [preference] = await tx
          .select()
          .from(notificationPreferences)
          .where(eq(notificationPreferences.userId, p.userId));
        const devices = await tx
          .select({ token: pushDevices.fcmToken })
          .from(pushDevices)
          .where(eq(pushDevices.userId, p.userId));
        if (preference?.emergencyPush === false || !devices.length)
          status = 'unavailable';
        else {
          const result = await this.sender
            .send(
              devices.map((d) => d.token),
              {
                eventId: p.id,
                recipientId: p.userId,
                siteId: c.siteId,
                incidentId: c.id,
                type: 'incident_' + p.type,
                // 괜찮다는 소식은 가는 사람에게만 소리를 낸다. 나머지는 알림 글만 조용히 바뀐다.
                ...((p.type === 'worker_safe' || p.type === 'taken') &&
                  c.responderId && { responderId: c.responderId }),
              },
              ttl,
            )
            .catch(() => ({ accepted: false, invalidTokens: [] as string[] }));
          if (result.invalidTokens.length)
            await tx
              .delete(pushDevices)
              .where(
                and(
                  eq(pushDevices.userId, p.userId),
                  inArray(pushDevices.fcmToken, result.invalidTokens),
                ),
              );
          status = result.accepted
            ? 'sent'
            : attempts < 3
              ? 'queued'
              : 'failed';
        }
      }
      const finishedAt = this.now();
      await tx
        .update(incidentPushes)
        .set({
          status,
          attempts,
          sentAt: status === 'sent' ? finishedAt : p.sentAt,
          nextAttemptAt: new Date(finishedAt.getTime() + attempts * 2000),
        })
        .where(eq(incidentPushes.id, p.id));
      if (status === 'sent' && p.type === 'alert') {
        await tx
          .update(incidentRecipients)
          .set({ sentAt: finishedAt })
          .where(
            and(
              eq(incidentRecipients.incidentId, c.id),
              eq(incidentRecipients.userId, p.userId),
              isNull(incidentRecipients.sentAt),
            ),
          );
      }
    });
  }
  stopDispatch() {
    this.stopping = true;
  }
}
