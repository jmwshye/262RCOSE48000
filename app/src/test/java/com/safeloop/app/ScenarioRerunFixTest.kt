package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

/** 12월 9일 사람마다 폰 한 대로 다시 돌린 시나리오에서 찾은 문제 중 화면 없이 확인할 수 있는 규칙. */
class ScenarioRerunFixTest {
    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun peerTaskDoesNotSendWorkerToSomeoneWhoIsNotHere() {
        val base = WorkerState(preview = false, buddyName = "가짜 반장")
        // 짝이 아직 없으면 '배정 대기 님과'로 쓰지 않는다.
        assertEquals("안전 동료가 정해지면 서로 찍어요", peerTaskDetail(base.copy(buddyId = null)))
        // 짝이 아직 출근 전이면 지금 찍으라고 하지 않는다.
        assertEquals("가짜 반장 님이 출근하면 서로 찍어요", peerTaskDetail(base.copy(buddyId = "f", buddyAttendanceId = null)))
        assertEquals("가짜 반장 님과 · 1분이면 끝나요", peerTaskDetail(base.copy(buddyId = "f", buddyAttendanceId = "shift")))
        // 반장이 먼저 퇴근하면 짝은 그대로라, 찾으러 가지 않게 오늘은 찍을 수 없다고 쓴다.
        val left = base.copy(buddyId = "f", buddyAttendanceId = "shift", buddyLeft = true)
        assertEquals("가짜 반장 님이 퇴근해 오늘은 서로 찍을 수 없어요", peerTaskDetail(left))
        assertTrue(left.peerUnavailable())
        assertFalse(base.copy(buddyId = "f", buddyAttendanceId = "shift").peerUnavailable())
    }

    @Test fun foremanWithoutBuddySkipsBuddySteps() {
        val foreman = WorkerState(preview = false, siteForeman = true, buddyId = null)
        assertTrue(foreman.soloForeman())
        // 반장이라도 짝이 정해졌으면 서로 찍기를 한다.
        assertFalse(foreman.copy(buddyId = "w").soloForeman())
        assertFalse(WorkerState(preview = false, buddyId = null).soloForeman())
    }

    @Test fun checksWithIssuesAreNotReadAsAllFine() {
        assertEquals("개선 필요 2 · 모름 1", WorkerState(checks = listOf("개선 필요", "모름", "개선 필요")).checkIssueText())
        assertNull(WorkerState(checks = listOf("", "", "")).checkIssueText())
        assertNull(WorkerState(checks = listOf("괜찮아요", "괜찮아요", "괜찮아요")).checkIssueText())
    }

    @Test fun multiDayShiftShowsBothDates() {
        // 12월 6일 14:03 출근, 12월 9일 20:18 퇴근(한국 시각).
        val start = at("2026-12-06T05:03:00Z")
        val end = at("2026-12-09T11:18:00Z")
        assertTrue(multiDayShift(start, end))
        assertEquals("12월 6일 14:03 ~ 12월 9일 20:18", shiftSpanText(start, end))
        val sameDayEnd = at("2026-12-06T09:00:00Z")
        assertFalse(multiDayShift(start, sameDayEnd))
        assertEquals("14:03 ~ 18:00", shiftSpanText(start, sameDayEnd))
        // 며칠 근무에도 일당은 한 번만 붙으므로 하루치라고 쓴다.
        assertEquals("예상 일당 · 하루치", wageLabel(multiDay = true))
        assertEquals("예상 일당", wageLabel(multiDay = false))
    }

    @Test fun noticesSayWhatToDo() {
        val types = listOf(
            "incident_alert", "incident_unanswered", "incident_verification_overdue", "incident_observation",
            "incident_worker_safe", "incident_closed", "work_prompt", "high_risk", "high_risk_end",
            "safety_review", "risk_action", "buddy_changed", "correction_reviewed",
        )
        types.forEach { type ->
            assertNotEquals(type, "앱에서 확인해 주세요.", noticeText(type))
            assertFalse(type, noticeText(type).contains("최신 현장 기록"))
        }
        assertTrue(noticeText("risk_action").contains("나에게 조치를 맡긴"))
    }

    @Test fun buddyAndCorrectionNoticesAreQuietAndBuddyKeepsOneSlot() {
        listOf("buddy_changed", "correction_reviewed").forEach {
            assertTrue(it, infoOnlyPush(it))
            assertTrue(it, quietPush(it, null, "me"))
        }
        // 하루에 짝이 여러 번 바뀌어도 내 근무 하나에 알림 한 칸만 남는다.
        assertEquals(pushSlot("buddy_changed", null, "shift", "e1"), pushSlot("buddy_changed", null, "shift", "e2"))
        assertNotEquals(pushSlot("correction_reviewed", null, "c1", "e1"), pushSlot("correction_reviewed", null, "c1", "e2"))
    }

    @Test fun oneMissedRefreshDoesNotSayOffline() {
        val offline = java.io.IOException("timeout")
        assertFalse(showConnectionProblem(offline, misses = 1))
        assertTrue(showConnectionProblem(offline, misses = 2))
        // 권한·현장 문제처럼 연결과 무관한 오류는 바로 보인다.
        assertTrue(showConnectionProblem(IllegalStateException("site"), misses = 1))
    }

    @Test fun otherDaySafetyRecordsAreNotTitledToday() {
        assertEquals("오늘의 기록", timelineTitle("2026-12-10", today = "2026-12-10"))
        // 달력에서 어제를 골라 열면 어제 기록이다. 오늘 서로 찍기를 한 것으로 착각하지 않게 날짜를 쓴다.
        assertEquals("12월 9일의 기록", timelineTitle("2026-12-09", today = "2026-12-10"))
        assertEquals("2025년 12월 31일의 기록", timelineTitle("2025-12-31", today = "2026-01-02"))
    }
}
