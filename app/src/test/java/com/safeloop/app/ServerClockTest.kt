package com.safeloop.app

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ServerClockTest {
    @After fun clear() = ServerClock.reset()

    @Test fun phoneClockAheadStillCountsTheServerFifteenSeconds() {
        val phoneNow = 1_000_000_000L
        // 폰이 서버보다 90초 빠르다. 서버 Date는 초 단위로 버려진 값이다.
        ServerClock.record(serverDateMs = phoneNow - 90_000L, receivedAtMs = phoneNow)
        val serverDue = (phoneNow - 90_000L) + 15_000L
        val call = WorkerCall("c", subject = "worker", deadline = ServerClock.toLocal(serverDue))
        assertEquals(15L, call.remainingSeconds(phoneNow))
        assertEquals(serverDue, ServerClock.toServer(call.deadline))
    }

    @Test fun smallDifferencesAndMissingValuesAreLeftAlone() {
        ServerClock.record(serverDateMs = 10_000L, receivedAtMs = 11_000L)
        assertEquals(0L, ServerClock.offsetMs)
        ServerClock.record(serverDateMs = 0L, receivedAtMs = 99_000L)
        assertEquals(0L, ServerClock.offsetMs)
        ServerClock.record(serverDateMs = 100_000L, receivedAtMs = 10_000L)
        assertEquals(0L, ServerClock.toLocal(0L))
        assertEquals(10_000L - 500L, ServerClock.toLocal(100_000L))
    }

    @Test fun expiredSelfCheckSaysCallsAreGoingOutUnlessOffline() {
        assertEquals("응답이 없으면 안전 동료와 반장님께 알림이 가요.", selfCheckNote(3, preview = false, connected = true))
        assertEquals("동료와 반장님께 알리고 있어요.", selfCheckNote(0, preview = false, connected = true))
        assertEquals("응답 시간이 지났어요. 동료에게 알림이 갔는지 알 수 없어요.", selfCheckNote(0, preview = false, connected = false))
        assertEquals("응답 시간이 지났어요. 체험이라 실제로 알리지 않아요.", selfCheckNote(0, preview = true, connected = true))
    }

    @Test fun deviceReadingsAreSentInServerTimeSoAFastPhoneIsNotRejected() {
        // 폰이 서버보다 90초 빠르면 폰 시각 그대로는 서버가 미래 값(10초 초과)이라 거절한다.
        val phoneNow = System.currentTimeMillis()
        ServerClock.record(serverDateMs = phoneNow - 90_000L, receivedAtMs = phoneNow)
        val sent = java.time.Instant.parse(serverInstantNow()).toEpochMilli()
        val serverNow = phoneNow - 89_500L
        assertTrue(sent - serverNow in -1_000L..10_000L)
    }
}
