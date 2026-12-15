import { Injectable, NotFoundException } from '@nestjs/common';
import { and, asc, desc, eq, isNull, lte, ne, or } from 'drizzle-orm';
import { DatabaseService } from '../database.service.js';
import {
  attendances,
  peerChecks,
  safetyReviews,
  shiftDevices,
  siteMemberships,
  users,
  workPrompts,
} from '../database/schema.js';
import { incidents } from '../database/incident-schema.js';
import { IncidentService } from '../incidents/incident.service.js';
import { candidateLocationMaxAgeMs } from '../incidents/candidate-selection.js';
import { appendEvent, bindPhoto } from '../records/records.js';
import { enqueueNotice, noticeBuddyChanged } from '../records/notices.js';
import { denySite, requireSiteForeman } from '../sites/site-access.js';
import type { DeviceInput, PeerInput } from './attendance.schemas.js';
import { conflict, lockSite } from './shift-operations.js';
import { workDateAt } from './work-time.js';

// 앱은 감시 중 30초마다 휴대 상태를 보낸다. 5분 안에 잰 값이면 받아 두지만,
// 동료 화면에 '휴대 중'으로 보여 주는 것은 2분까지다(신호 4번을 놓친 셈).
// 앱이 강제로 꺼져 감시가 멈췄는데 동료 화면에 5분 동안 '휴대 중'으로 남으면 지켜지고 있다고 믿게 된다.
const freshnessMs = 5 * 60_000;
const displayFreshnessMs = 2 * 60_000;
function deviceStatus(row: typeof shiftDevices.$inferSelect | null, now: Date) {
  const fresh =
    row &&
    now.valueOf() -
      Math.min(row.observedAt.valueOf(), row.receivedAt.valueOf()) <
      displayFreshnessMs;
  return {
    state: fresh ? row.state : 'unverified',
    lastSeenAt: row?.receivedAt ?? null,
  };
}

type WorkPrompt = typeof workPrompts.$inferSelect;

/**
 * 고위험 작업 시작 때 묻는 확인에 답하기 전에(만료 전에) 고위험을 끝냈으면 그 요청은 취소다.
 * 지금은 시작·끝 때 묻지 않는다(12월 9일). 그 전에 만든 기록을 하루 내내 '안전 미확인'으로 남기지 않으려고 둔다.
 * 이미 만료돼 '안전 미확인'이 된 뒤에 끝냈으면 그대로 둔다.
 */
function endedBeforeAnswer(p: WorkPrompt, siblings: WorkPrompt[]) {
  return (
    p.kind === 'high_risk_start' &&
    siblings.some(
      (q) =>
        q.kind === 'high_risk_end' &&
        q.dueAt > p.dueAt &&
        q.dueAt < p.expiresAt,
    )
  );
}

function promptState(
  p: WorkPrompt,
  now: Date,
  end: Date | null,
  siblings: WorkPrompt[],
) {
  if (p.response) return p.response;
  if (end && end < p.dueAt) return 'cancelled';
  if (endedBeforeAnswer(p, siblings)) return 'cancelled';
  if (now >= p.expiresAt || end) return 'unverified';
  return now < p.dueAt ? 'scheduled' : 'pending';
}

function ensureActive(record: typeof attendances.$inferSelect) {
  if (!record.siteId || record.checkedOutAt) {
    conflict('SHIFT_NOT_ACTIVE', '오늘 근무 중인 기록에서만 처리할 수 있어요.');
  }
  return record.siteId;
}

@Injectable()
export class WorkflowService {
  constructor(
    private readonly database: DatabaseService,
    private readonly incidents: IncidentService,
  ) {}

  async device(userId: string, id: string, input: DeviceInput) {
    return this.database.db.transaction(async (tx) => {
      const [shift] = await tx
        .select()
        .from(attendances)
        .where(and(eq(attendances.id, id), eq(attendances.userId, userId)))
        .for('no key update');
      if (!shift) throw new NotFoundException();
      const now = new Date();
      ensureActive(shift);
      const observedAt = new Date(input.observedAt);
      const [prior] = await tx
        .select()
        .from(shiftDevices)
        .where(eq(shiftDevices.attendanceId, id));
      if (prior && observedAt <= prior.observedAt)
        return { device: deviceStatus(prior, now) };
      const age = now.valueOf() - observedAt.valueOf();
      if (age < -10_000 || age >= freshnessMs)
        conflict('DEVICE_READING_STALE', '최신 기기 상태를 다시 보내 주세요.');
      const capturedAt = input.location
        ? Date.parse(input.location.capturedAt)
        : NaN;
      const location =
        input.state === 'carried' &&
        input.location &&
        capturedAt >=
          Math.max(
            shift.checkedInAt.valueOf(),
            now.valueOf() - candidateLocationMaxAgeMs,
          ) &&
        capturedAt <= observedAt.valueOf()
          ? input.location
          : null;
      const values = {
        state: input.state,
        observedAt,
        receivedAt: now,
        location,
      };
      const [current] = await tx
        .insert(shiftDevices)
        .values({ attendanceId: id, ...values })
        .onConflictDoUpdate({ target: shiftDevices.attendanceId, set: values })
        .returning();
      return { device: deviceStatus(current, now) };
    });
  }

  async context(userId: string, id: string) {
    const db = this.database.db;
    const [own] = await db
      .select({ shift: attendances, device: shiftDevices })
      .from(attendances)
      .leftJoin(shiftDevices, eq(shiftDevices.attendanceId, attendances.id))
      .where(and(eq(attendances.id, id), eq(attendances.userId, userId)));
    if (!own) throw new NotFoundException();
    const { shift } = own;
    const now = new Date();
    const active = !shift.checkedOutAt;
    const prompts = await db
      .select()
      .from(workPrompts)
      .where(eq(workPrompts.attendanceId, id))
      .orderBy(asc(workPrompts.dueAt));
    let buddy: null | {
      userId: string;
      name: string;
      attendanceId: string | null;
      // 짝이 오늘 근무를 이미 퇴근했으면 그 시각. 반장이 먼저 퇴근해도 짝은 바뀌지 않아(반장은 늘 부름),
      // 앱이 "반장님과 서로 찍기"를 계속 안내하지 않게 알려 준다.
      checkedOutAt: Date | null;
      zone: string | null;
      highRiskTask: string | null;
      device: ReturnType<typeof deviceStatus> | null;
      callable: boolean;
    } = null;
    if (shift.siteId && shift.buddyUserId) {
      const [row] = await db
        .select({
          userId: users.id,
          name: users.name,
          attendanceId: attendances.id,
          zone: attendances.zone,
          highRiskTask: attendances.highRiskTask,
          deviceRow: shiftDevices,
          ended: attendances.checkedOutAt,
        })
        .from(users)
        .leftJoin(
          attendances,
          and(
            eq(attendances.userId, users.id),
            eq(attendances.siteId, shift.siteId),
            eq(attendances.workDate, shift.workDate),
          ),
        )
        .leftJoin(shiftDevices, eq(shiftDevices.attendanceId, attendances.id))
        .where(eq(users.id, shift.buddyUserId));
      if (row) {
        const { deviceRow, ended, ...identity } = row;
        buddy = {
          ...identity,
          checkedOutAt: ended,
          highRiskTask: active && !ended ? identity.highRiskTask : null,
          device:
            active && !ended && row.attendanceId
              ? deviceStatus(deviceRow, now)
              : null,
          // 출근 전·퇴근·출근 24시간이 지난 근무면 지정 동료로 부르지 않는다(반장은 늘 부름).
          callable: await this.incidents.callable(
            shift.siteId,
            row.userId,
            now,
          ),
        };
      }
    }
    const pairs = await db
      .select()
      .from(peerChecks)
      .where(
        or(
          and(
            eq(peerChecks.attendanceId, id),
            buddy ? eq(peerChecks.checkerUserId, buddy.userId) : undefined,
          ),
          buddy?.attendanceId
            ? and(
                eq(peerChecks.attendanceId, buddy.attendanceId),
                eq(peerChecks.checkerUserId, userId),
              )
            : undefined,
        ),
      );
    return {
      buddy,
      device: active ? deviceStatus(own.device, now) : null,
      peerChecks: pairs,
      prompts: prompts.map((p) => ({
        ...p,
        state: promptState(p, now, shift.checkedOutAt, prompts),
      })),
    };
  }

  async checkPeer(userId: string, id: string, input: PeerInput) {
    return this.database.db.transaction(async (tx) => {
      const [target] = await tx
        .select()
        .from(attendances)
        .where(eq(attendances.id, id))
        .for('no key update');
      if (!target || target.buddyUserId !== userId || target.userId === userId)
        throw new NotFoundException();
      const now = new Date();
      const siteId = ensureActive(target);
      const [previous] = await tx
        .select()
        .from(peerChecks)
        .where(
          and(
            eq(peerChecks.attendanceId, id),
            eq(peerChecks.checkerUserId, userId),
          ),
        );
      const photoId = input.photoId ?? null;
      if (previous?.outcome === input.outcome && previous.photoId === photoId)
        return { check: previous };
      if (photoId)
        await bindPhoto(tx, {
          photoId,
          siteId,
          ownerId: userId,
          purpose: 'ppe',
          entityId: id,
          viewerIds: [target.userId],
          // 불일치를 고쳤다고 다시 저장할 때는 불일치 기록 뒤에 찍어 올린 사진만 받는다.
          ...(previous?.outcome === 'mismatch' && input.outcome === 'checked'
            ? {
                notBefore: previous.checkedAt,
                earlyError: {
                  code: 'PHOTO_BEFORE_MISMATCH',
                  message:
                    '불일치를 기록한 뒤 고치고 새로 찍은 사진을 선택해 주세요.',
                },
              }
            : {}),
        });
      const fields = { outcome: input.outcome, photoId, checkedAt: now };
      const [check] = await tx
        .insert(peerChecks)
        .values({ attendanceId: id, checkerUserId: userId, ...fields })
        .onConflictDoUpdate({
          target: [peerChecks.attendanceId, peerChecks.checkerUserId],
          set: fields,
        })
        .returning();
      const type =
        input.outcome === 'mismatch'
          ? 'peer.mismatch'
          : previous?.outcome === 'mismatch'
            ? 'peer.remediated'
            : 'peer.confirmed';
      await appendEvent(tx, {
        siteId,
        entityId: id,
        actorId: userId,
        subjectId: target.userId,
        type,
        source: 'human',
        details: { photoId },
      });
      return { check };
    });
  }

  async highRisk(userId: string, id: string, task: string | null) {
    return this.database.db.transaction(async (tx) => {
      const [record] = await tx
        .select()
        .from(attendances)
        .where(and(eq(attendances.id, id), eq(attendances.userId, userId)))
        .for('no key update');
      if (!record) throw new NotFoundException();
      const now = new Date();
      const siteId = ensureActive(record);
      const highRiskStartedAt = task ? (record.highRiskStartedAt ?? now) : null;
      if (record.highRiskTask !== task) {
        if (record.highRiskTask && task)
          conflict(
            'HIGH_RISK_ACTIVE',
            '진행 중인 고위험 작업을 먼저 종료해 주세요.',
          );
        await tx
          .update(attendances)
          .set({ highRiskTask: task, highRiskStartedAt })
          .where(eq(attendances.id, id));
        const event = await appendEvent(tx, {
          siteId,
          entityId: id,
          actorId: userId,
          subjectId: userId,
          type: task ? 'work.high_risk_started' : 'work.high_risk_ended',
          source: 'human',
          details: { task },
        });
        // 시작·끝 버튼은 본인이 폰으로 직접 누른다. 그 자리에서 "안전하신가요?"를 다시 묻지 않는다.
        // 끝내자마자 다른 동료를 도우러 가면 답할 틈이 없어 하루 내내 '안전 미확인'으로 남았다.
        if (record.buddyUserId)
          await enqueueNotice(tx, {
            siteId,
            recipientId: record.buddyUserId,
            kind: task ? 'high_risk' : 'high_risk_end',
            entityId: id,
            uniqueKey: `high-risk:${event.id}:${record.buddyUserId}`,
          });
      }
      return { highRiskTask: task, highRiskStartedAt };
    });
  }

  async answerPrompt(
    userId: string,
    id: string,
    promptId: string,
    answer: 'okay' | 'help_needed',
  ) {
    return this.database.db.transaction(async (tx) => {
      const [row] = await tx
        .select({ prompt: workPrompts, shift: attendances })
        .from(workPrompts)
        .innerJoin(attendances, eq(attendances.id, workPrompts.attendanceId))
        .where(
          and(
            eq(workPrompts.id, promptId),
            eq(attendances.id, id),
            eq(attendances.userId, userId),
          ),
        )
        .for('no key update');
      if (!row || !row.shift.siteId) throw new NotFoundException();
      const { prompt, shift } = row;
      if (prompt.response === answer) return { prompt };
      const now = new Date();
      const siteId = ensureActive(shift);
      const siblings = await tx
        .select()
        .from(workPrompts)
        .where(eq(workPrompts.attendanceId, shift.id));
      if (promptState(prompt, now, shift.checkedOutAt, siblings) !== 'pending')
        conflict('CHECK_IN_NOT_PENDING', '지금 응답할 확인 요청이 없어요.');
      if (answer === 'help_needed')
        await this.incidents.open(tx, userId, {
          siteId,
          requestId: promptId,
          source: 'manual_help',
        });
      const [saved] = await tx
        .update(workPrompts)
        .set({ response: answer, answeredAt: now })
        .where(eq(workPrompts.id, promptId))
        .returning();
      await appendEvent(tx, {
        siteId,
        entityId: promptId,
        actorId: userId,
        subjectId: userId,
        type: 'work.check_in_answered',
        source: 'human',
        details: { response: answer, kind: prompt.kind },
      });
      return { prompt: saved };
    });
  }

  async reassign(
    siteId: string,
    userId: string,
    worker: string,
    buddy: string,
  ) {
    return this.database.db.transaction(async (tx) => {
      const site = await lockSite(tx, siteId);
      if (site.foremanUserId !== userId) denySite();
      if (worker === buddy)
        conflict('BUDDY_SELF', '다른 동료를 선택해 주세요.');
      const active = await tx
        .select()
        .from(attendances)
        .where(
          and(eq(attendances.siteId, siteId), isNull(attendances.checkedOutAt)),
        );
      const first = active.find((r) => r.userId === worker);
      const second = active.find((r) => r.userId === buddy);
      if (!first || (!second && buddy !== site.foremanUserId))
        throw new NotFoundException();
      if (worker === site.foremanUserId)
        conflict(
          'BUDDY_FOREMAN',
          '작업자를 먼저 선택하고 반장을 확인 담당으로 지정해 주세요.',
        );
      if (
        first.buddyUserId === buddy &&
        (buddy === site.foremanUserId || second?.buddyUserId === worker)
      )
        return { workerId: worker, buddyId: buddy };
      const now = new Date();
      for (const rec of active) {
        if (
          rec.userId === worker ||
          rec.userId === site.foremanUserId ||
          rec.userId === buddy
        )
          continue;
        if (
          rec.buddyUserId === worker ||
          (buddy !== site.foremanUserId && rec.buddyUserId === buddy)
        ) {
          await tx
            .update(attendances)
            .set({ buddyUserId: site.foremanUserId })
            .where(eq(attendances.id, rec.id));
          await noticeBuddyChanged(tx, siteId, rec, site.foremanUserId, now);
        }
      }
      await tx
        .update(attendances)
        .set({ buddyUserId: buddy })
        .where(eq(attendances.id, first.id));
      if (first.buddyUserId !== buddy)
        await noticeBuddyChanged(tx, siteId, first, buddy, now);
      if (second && buddy !== site.foremanUserId) {
        await tx
          .update(attendances)
          .set({ buddyUserId: worker })
          .where(eq(attendances.id, second.id));
        if (second.buddyUserId !== worker)
          await noticeBuddyChanged(tx, siteId, second, worker, now);
      }
      await appendEvent(tx, {
        siteId,
        entityId: first.id,
        actorId: userId,
        subjectId: worker,
        type: 'peer.assigned',
        source: 'human',
        details: { buddyId: buddy },
      });
      return { workerId: worker, buddyId: buddy };
    });
  }

  async workers(siteId: string, userId: string) {
    const db = this.database.db;
    const site = await requireSiteForeman(db, siteId, userId);
    const now = new Date();
    const day = workDateAt(now);
    const rows = await db
      .select({
        userId: users.id,
        name: users.name,
        profileOccupation: siteMemberships.occupation,
        profileZone: siteMemberships.zone,
        shift: attendances,
        device: shiftDevices,
        peer: peerChecks,
      })
      .from(siteMemberships)
      .innerJoin(users, eq(users.id, siteMemberships.userId))
      .leftJoin(
        attendances,
        and(
          eq(attendances.userId, users.id),
          eq(attendances.siteId, siteId),
          or(eq(attendances.workDate, day), isNull(attendances.checkedOutAt)),
        ),
      )
      .leftJoin(
        peerChecks,
        and(
          eq(peerChecks.attendanceId, attendances.id),
          eq(peerChecks.checkerUserId, attendances.buddyUserId),
        ),
      )
      .leftJoin(shiftDevices, eq(shiftDevices.attendanceId, attendances.id))
      .where(
        and(
          eq(siteMemberships.siteId, siteId),
          ne(siteMemberships.userId, site.foremanUserId),
        ),
      )
      .orderBy(asc(users.name), asc(users.id));
    const prompts = await db
      .select({ prompt: workPrompts, worker: attendances.userId })
      .from(workPrompts)
      .innerJoin(attendances, eq(attendances.id, workPrompts.attendanceId))
      .where(
        and(
          eq(attendances.siteId, siteId),
          or(eq(attendances.workDate, day), isNull(attendances.checkedOutAt)),
          lte(workPrompts.dueAt, now),
        ),
      )
      .orderBy(desc(workPrompts.dueAt));
    const latest = new Map<string, WorkPrompt>();
    // 같은 근무의 요청끼리 묶는다. 고위험을 끝냈으면 답하지 않은 시작 요청은 취소로 본다.
    const byShift = new Map<string, WorkPrompt[]>();
    for (const row of prompts) {
      if (!latest.has(row.worker)) latest.set(row.worker, row.prompt);
      const shiftPrompts = byShift.get(row.prompt.attendanceId) ?? [];
      shiftPrompts.push(row.prompt);
      byShift.set(row.prompt.attendanceId, shiftPrompts);
    }
    const incoming = new Map(rows.map((row) => [row.userId, row.peer]));
    return {
      workers: rows.map(
        ({
          shift,
          device,
          peer,
          userId: worker,
          name,
          profileOccupation,
          profileZone,
        }) => {
          const prompt = latest.get(worker);
          const reverse = incoming.get(shift?.buddyUserId ?? '');
          const evidence =
            shift?.buddyUserId === site.foremanUserId
              ? [peer]
              : [peer, reverse?.checkerUserId === worker ? reverse : null];
          return {
            userId: worker,
            name,
            occupation: shift?.occupation ?? profileOccupation,
            zone: shift?.zone ?? profileZone,
            attendanceId: shift?.id ?? null,
            checkedInAt: shift?.checkedInAt ?? null,
            checkedOutAt: shift?.checkedOutAt ?? null,
            buddyUserId: shift?.buddyUserId ?? null,
            highRiskTask: shift?.highRiskTask ?? null,
            device:
              shift && !shift.checkedOutAt ? deviceStatus(device, now) : null,
            locationStatus: shift?.locationStatus ?? null,
            peerStatus: evidence.some((check) => check?.outcome === 'mismatch')
              ? 'mismatch'
              : evidence.some((check) => !check)
                ? 'pending'
                : evidence.every((check) => check?.photoId)
                  ? 'photo_confirmed'
                  : 'statement_only',
            checkInStatus: prompt
              ? promptState(
                  prompt,
                  now,
                  shift?.checkedOutAt ?? null,
                  byShift.get(prompt.attendanceId) ?? [],
                )
              : null,
          };
        },
      ),
    };
  }

  /**
   * 관리자 웹 실시간 위치 도면(W-10). 출근 중인 사람의 마지막 휴대 보고와 위치 하나만 준다(지나온 길 없음).
   * 받은 지 5분 넘은 위치는 내보내지 않는다. 퇴근하면 휴대 보고가 지워져 응답에서 빠진다.
   * 상태(최신·오래됨·끊김 등) 판정은 서버 now를 기준으로 웹이 한다.
   */
  async liveLocations(siteId: string, userId: string) {
    const db = this.database.db;
    const site = await requireSiteForeman(db, siteId, userId);
    const now = new Date();
    const rows = await db
      .select({
        userId: users.id,
        name: users.name,
        profileOccupation: siteMemberships.occupation,
        shift: attendances,
        device: shiftDevices,
      })
      .from(attendances)
      .innerJoin(users, eq(users.id, attendances.userId))
      .leftJoin(
        siteMemberships,
        and(
          eq(siteMemberships.siteId, attendances.siteId),
          eq(siteMemberships.userId, attendances.userId),
        ),
      )
      .leftJoin(shiftDevices, eq(shiftDevices.attendanceId, attendances.id))
      .where(
        and(
          eq(attendances.siteId, siteId),
          isNull(attendances.checkedOutAt),
          ne(attendances.userId, site.foremanUserId),
        ),
      )
      .orderBy(asc(users.name), asc(users.id));
    const open = await db
      .select({
        id: incidents.id,
        workerId: incidents.workerId,
        responderId: incidents.responderId,
      })
      .from(incidents)
      .where(and(eq(incidents.siteId, siteId), isNull(incidents.closedAt)));
    const calls = new Map<
      string,
      { incidentId: string; role: 'subject' | 'responder' }
    >();
    for (const call of open) {
      if (call.responderId)
        calls.set(call.responderId, { incidentId: call.id, role: 'responder' });
      calls.set(call.workerId, { incidentId: call.id, role: 'subject' });
    }
    return {
      now: now.toISOString(),
      workers: rows.map(
        ({ userId: worker, name, profileOccupation, shift, device }) => {
          const fix = device?.location;
          const fresh =
            device &&
            fix &&
            now.valueOf() - device.receivedAt.valueOf() < freshnessMs;
          return {
            userId: worker,
            name,
            occupation: shift.occupation ?? profileOccupation ?? null,
            attendanceId: shift.id,
            checkedInAt: shift.checkedInAt,
            zone: shift.zone ?? null,
            device: device
              ? {
                  state: device.state,
                  observedAt: device.observedAt,
                  receivedAt: device.receivedAt,
                }
              : null,
            location: fresh
              ? {
                  latitude: fix.latitude,
                  longitude: fix.longitude,
                  accuracyM: fix.accuracyMeters,
                  capturedAt: fix.capturedAt,
                }
              : null,
            call: calls.get(worker) ?? null,
          };
        },
      ),
    };
  }

  async reviews(siteId: string, userId: string) {
    const db = this.database.db;
    await requireSiteForeman(db, siteId, userId);
    return {
      requests: await db
        .select({
          attendanceId: safetyReviews.attendanceId,
          userId: attendances.userId,
          name: users.name,
          workDate: attendances.workDate,
          zone: attendances.zone,
          fallHazard: attendances.fallHazard,
          floorAndGuardrail: attendances.floorAndGuardrail,
          protectiveEquipment: attendances.protectiveEquipment,
          requestedAt: safetyReviews.requestedAt,
          acknowledgedAt: safetyReviews.acknowledgedAt,
        })
        .from(safetyReviews)
        .innerJoin(attendances, eq(attendances.id, safetyReviews.attendanceId))
        .innerJoin(users, eq(users.id, attendances.userId))
        .where(
          and(eq(attendances.siteId, siteId), isNull(safetyReviews.resolvedAt)),
        )
        .orderBy(desc(safetyReviews.requestedAt)),
    };
  }

  async acknowledge(
    siteId: string,
    userId: string,
    id: string,
    expectedRequestedAt: Date,
  ) {
    return this.database.db.transaction(async (tx) => {
      await requireSiteForeman(tx, siteId, userId);
      // Take the same first lock as a worker editing this checklist.
      await tx
        .select({ id: attendances.id })
        .from(attendances)
        .where(and(eq(attendances.id, id), eq(attendances.siteId, siteId)))
        .for('no key update');
      const [row] = await tx
        .select({ review: safetyReviews, worker: attendances.userId })
        .from(safetyReviews)
        .innerJoin(attendances, eq(attendances.id, safetyReviews.attendanceId))
        .where(
          and(
            eq(attendances.siteId, siteId),
            eq(attendances.id, id),
            isNull(safetyReviews.resolvedAt),
          ),
        )
        .for('no key update');
      if (!row) throw new NotFoundException();
      if (row.review.requestedAt.valueOf() !== expectedRequestedAt.valueOf())
        conflict(
          'SAFETY_REVIEW_CHANGED',
          '점검 내용이 바뀌었어요. 새 항목을 확인해 주세요.',
        );
      if (row.review.acknowledgedAt) return { request: row.review };
      const [request] = await tx
        .update(safetyReviews)
        .set({ acknowledgedAt: new Date() })
        .where(eq(safetyReviews.attendanceId, id))
        .returning();
      await appendEvent(tx, {
        siteId,
        entityId: id,
        actorId: userId,
        subjectId: row.worker,
        type: 'safety_check.reviewed',
        source: 'human',
      });
      return { request };
    });
  }
}
