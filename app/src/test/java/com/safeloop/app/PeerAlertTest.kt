package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class PeerAlertTest {
    @Test fun remembersEachCallOnce() {
        val first = rememberAlerted(null, "a")
        assertEquals("a", first)
        // 푸시로 이미 알린 호출을 폴링이 다시 울리지 않는다.
        assertNull(rememberAlerted(first, "a"))
        assertEquals("a,b", rememberAlerted(first, "b"))
        // 오래된 것부터 버린다.
        assertEquals("b,c", rememberAlerted("a,b", "c", keep = 2))
    }

    @Test fun alertsOnlyInvitedCallsNobodyAccepted() {
        val me = CallRecipient("me", "가짜 동료", "buddy", "sent")
        val call = WorkerCall("c", subject = "worker", subjectName = "가짜 작업자", stage = "peer", recipients = listOf(me))
        assertEquals(listOf("c"), callsToAlert(listOf(call), "me").map { it.id })
        // 초대받지 않았거나, 내 호출이거나, 다른 동료가 수락했거나, 거절했거나, 끝난 호출은 울리지 않는다.
        assertTrue(callsToAlert(listOf(call), "other").isEmpty())
        assertTrue(callsToAlert(listOf(call), "worker").isEmpty())
        assertTrue(callsToAlert(listOf(call.accept("other")), "me").isEmpty())
        assertTrue(callsToAlert(listOf(call.copy(recipients = listOf(me.copy(declinedAt = 1L)))), "me").isEmpty())
        assertTrue(callsToAlert(listOf(call.copy(status = "closed")), "me").isEmpty())
    }

    @Test fun takenCallsAreThoseSomeoneElseAcceptedWhileIWasStillAsked() {
        val going = CallRecipient("b", "가짜 동료", "buddy", "sent")
        val waiting = CallRecipient("c", "가짜 동료2", "zone", "sent")
        val declined = CallRecipient("d", "가짜 동료3", "zone", "sent", declinedAt = 1L)
        val call = WorkerCall("i1", subject = "a", stage = "peer", recipients = listOf(going, waiting, declined)).accept("b")
        assertEquals(listOf("i1"), callsTakenByOthers(listOf(call), "c").map { it.id })
        // 거절한 사람, 수락한 사람, 본인, 불리지 않은 사람, 끝난 호출은 아니다.
        assertTrue(callsTakenByOthers(listOf(call), "d").isEmpty())
        assertTrue(callsTakenByOthers(listOf(call), "b").isEmpty())
        assertTrue(callsTakenByOthers(listOf(call), "a").isEmpty())
        assertTrue(callsTakenByOthers(listOf(call), "x").isEmpty())
        assertTrue(callsTakenByOthers(listOf(call.copy(status = "closed")), "c").isEmpty())
    }

    @Test fun takenNoticeNamesWhoIsGoing() {
        val incident = mapOf("responderId" to "b", "recipients" to listOf(mapOf("userId" to "c", "name" to "가짜 동료2"), mapOf("userId" to "b", "name" to "가짜 동료")))
        assertEquals("가짜 동료", responderName(incident))
        assertNull(responderName(mapOf("responderId" to null)))
        assertNull(responderName(null))
        assertEquals("가짜 동료 님이 확인하러 가고 있어요", takenTitle("가짜 동료"))
        assertEquals("다른 동료가 확인하러 가고 있어요", takenTitle(null))
    }

    @Test fun safeNewsRingsOnlyForThePersonGoing() {
        assertFalse(quietPush("incident_worker_safe", "b", "b"))
        assertTrue(quietPush("incident_worker_safe", "b", "c"))
        assertTrue(quietPush("incident_worker_safe", null, "c"))
        // 동료의 고위험 작업 시작·끝, 마무리는 울리지 않는다. 할 일이 있는 소식은 울린다.
        assertTrue(quietPush("high_risk", null, "c"))
        assertTrue(quietPush("high_risk_end", null, "c"))
        assertTrue(quietPush("incident_closed", null, "c"))
        assertFalse(quietPush("incident_verification_overdue", null, "f"))
        assertFalse(quietPush("work_prompt", null, "c"))
    }

    @Test fun clearsAlertsNoLongerWaitingForMe() {
        // 알린 a·b 가운데 b만 아직 내 응답을 기다린다 → a 알림을 지운다.
        assertEquals(listOf("a"), staleAlerts("a,b", setOf("b")))
        assertTrue(staleAlerts(null, emptySet()).isEmpty())
    }

    @Test fun cancelsOnlyAlertsStillShowing() {
        // 알린 a·b·c 가운데 c는 아직 기다리고, b 알림은 이미 지워졌다 → a만 지운다. 폴링마다 b를 또 지우지 않는다.
        assertEquals(listOf("a".hashCode()), alertsToCancel("a,b,c", setOf("c"), setOf("a".hashCode(), "c".hashCode())))
        assertTrue(alertsToCancel("a,b", emptySet(), emptySet()).isEmpty())
        // 떠 있는 알림을 읽지 못하면 예전처럼 모두 지운다.
        assertEquals(listOf("a".hashCode(), "b".hashCode()), alertsToCancel("a,b", emptySet(), null))
    }
}
