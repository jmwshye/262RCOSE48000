import { siteNotices, type noticeKinds } from '../database/record-schema.js';
import type { Tx } from './records.js';

/**
 * 안전 동료가 바뀐 사람에게 알린다. 다른 사람이 퇴근·출근하거나 반장이 바꾸면 본인은 모르고 지나가기 쉽다.
 * 같은 근무에서 여러 번 바뀔 수 있어 바뀐 시각까지 키에 넣는다.
 */
export function noticeBuddyChanged(
  tx: Tx,
  siteId: string,
  shift: { id: string; userId: string },
  buddyId: string,
  at = new Date(),
) {
  return enqueueNotice(tx, {
    siteId,
    recipientId: shift.userId,
    kind: 'buddy_changed',
    entityId: shift.id,
    uniqueKey: `buddy:${shift.id}:${buddyId}:${at.toISOString()}`,
  });
}

export async function enqueueNotice(
  tx: Tx,
  notice: {
    siteId: string;
    recipientId: string;
    kind: (typeof noticeKinds)[number];
    entityId: string;
    uniqueKey: string;
    availableAt?: Date;
  },
) {
  const availableAt = notice.availableAt ?? new Date();
  await tx
    .insert(siteNotices)
    .values({ ...notice, availableAt, nextAttemptAt: availableAt })
    .onConflictDoNothing({
      target: [
        siteNotices.siteId,
        siteNotices.recipientId,
        siteNotices.uniqueKey,
      ],
    });
}
