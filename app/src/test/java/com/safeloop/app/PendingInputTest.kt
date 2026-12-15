package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class PendingInputTest {
    @Test fun notCarriedSentOfflineStaysOnThisPhoneUntilSent() {
        val saved = pendingDevice("shift-1", "not_carried", "2026-12-04T01:00:00Z")
        // 서버가 아직 "휴대 중"이어도 오늘 근무에는 이 폰의 미휴대를 보인다(U5).
        assertEquals("not_carried", pendingDeviceState(saved, "shift-1"))
        // 다른 날 근무에는 쓰지 않는다.
        assertNull(pendingDeviceState(saved, "shift-2"))
        assertNull(pendingDeviceState(null, "shift-1"))
        // 그 요청이 끝나면 지운다. 더 새로 누른 값은 그 요청이 끝나도 남긴다.
        val body = mapOf("state" to "not_carried", "observedAt" to "2026-12-04T01:00:00Z")
        assertTrue(deviceSettledBy(saved, "/attendances/shift-1/device-status", body))
        assertFalse(deviceSettledBy(saved, "/attendances/shift-1/device-status", body + ("observedAt" to "2026-12-04T00:59:00Z")))
        assertFalse(deviceSettledBy(saved, "/incidents/x/worker-response", body))
    }

    @Test fun okayPressedOfflineIsKeptAndShownAsNotYetSent() {
        val me = "worker"
        val call = WorkerCall("c", subject = me, subjectName = "가짜 작업자", zone = "A구역", stage = "self", status = "pending", deadline = 15_000)
        val saved = pendingAnswer("c", "okay", "req-1", 9_000)
        val shown = withPendingAnswer(listOf(call), saved).single()
        assertEquals("okay", shown.workerResponse)
        assertEquals(9_000L, shown.respondedAt)
        assertTrue(shown.responsePending)
        // 답한 호출은 본인 확인 화면(3-1)을 다시 열지 않는다(U6).
        val state = WorkerState.live(me, "가짜 작업자")
        assertEquals("c", state.copy(calls = listOf(call)).selfCall?.id)
        assertNull(state.copy(calls = listOf(shown)).selfCall)
        // 서버가 이미 받은 응답·끝난 호출·다른 호출은 덮지 않는다.
        val answered = call.copy(stage = "peer", workerResponse = "okay")
        assertSame(answered, withPendingAnswer(listOf(answered), saved).single())
        val closed = call.copy(status = "closed")
        assertSame(closed, withPendingAnswer(listOf(closed), saved).single())
        val other = call.copy(id = "d")
        assertSame(other, withPendingAnswer(listOf(other), saved).single())
        // 같은 requestId 요청이 끝나야 지운다.
        assertTrue(answerSettledBy(saved, "/incidents/c/worker-response", mapOf("requestId" to "req-1", "response" to "okay")))
        assertFalse(answerSettledBy(saved, "/incidents/c/worker-response", mapOf("requestId" to "req-0", "response" to "okay")))
    }

    @Test fun helpPressedOfflineMovesToPeerCallScreen() {
        val call = WorkerCall("c", subject = "worker", subjectName = "가짜 작업자", zone = "A구역", stage = "self")
        val shown = withPendingAnswer(listOf(call), pendingAnswer("c", "help_needed", "req-2", 1L)).single()
        assertEquals("peer", shown.stage)
        assertEquals("help_needed", shown.workerResponse)
        assertTrue(shown.responsePending)
    }
}
