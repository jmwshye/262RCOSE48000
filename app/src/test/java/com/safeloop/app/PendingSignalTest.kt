package com.safeloop.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PendingSignalTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("safeloop", Context.MODE_PRIVATE)

    @Test fun unsentSignalOfThisShiftIsFoundSoNextImpactRealerts() {
        assertNull(pendingSignalFor(prefs, "session-1", "site-1"))
        prefs.edit().putString("pendingSignal", """{"requestId":"req-1","siteId":"site-1"}""").putString("signalSession", "session-1")
            .putString("signalSite", "site-1").putString("signalAttendance", "shift-1").putString("attendanceId", "shift-1").commit()
        // 이 근무의 못 보낸 신호가 있으면 새 충격을 버리지 않고 그 신호로 다시 울린다(U7).
        assertEquals("req-1", pendingSignalFor(prefs, "session-1", "site-1"))
        // 다른 로그인·현장·근무의 신호면 새 신호를 따로 만든다.
        assertNull(pendingSignalFor(prefs, "session-2", "site-1"))
        assertNull(pendingSignalFor(prefs, "session-1", "site-2"))
        prefs.edit().putString("attendanceId", "shift-2").commit()
        assertNull(pendingSignalFor(prefs, "session-1", "site-1"))
    }

    @Test fun serviceRetriesSoonThenEveryThirtySecondsForHalfAnHour() {
        // WorkManager가 멈춘 망에서도 서비스가 직접 다시 보낸다. 처음엔 빨리, 그 뒤 30초마다.
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 30_000L, 30_000L), (0..4).map(SignalRetry::delayMs))
        val tries = generateSequence(0) { it + 1 }.runningFold(0L) { sum, i -> sum + SignalRetry.delayMs(i) }.takeWhile { it < SignalRetry.WINDOW_MS }.count() - 1
        assertTrue("30분 동안 50번 넘게 시도: $tries", tries > 50)
    }

    @Test fun failedSendDoesNotAlarmSomeoneWhoAlreadySaidOkay() {
        // 앱 안 15초 창에서 "괜찮아요"를 누른 뒤 보내기가 실패해도 "119나 반장님께 연락하세요"로 울리지 않는다.
        assertFalse(alarmOnSignalFailure("req-1", null, "okay"))
        assertFalse(alarmOnSignalFailure("req-1", "req-1", null))
        // 답하지 않았거나 도움을 요청했으면 동료가 모를 수 있으니 울린다.
        assertTrue(alarmOnSignalFailure("req-1", null, null))
        assertTrue(alarmOnSignalFailure("req-1", null, "help_needed"))
        assertTrue(alarmOnSignalFailure("req-1", "req-0", null))
        prefs.edit().putString("signalReply", """{"requestId":"r","response":"okay"}""").commit()
        assertEquals("okay", signalReplyOf(prefs))
        prefs.edit().remove("signalReply").commit()
        assertNull(signalReplyOf(prefs))
    }

    @Test fun recoveredSignalReplacesTheFailedNotice() {
        // 5편: 연결이 돌아와 서버가 호출을 시작했는데 알림은 "아직 동료에게 알리지 못했어요"로 남았다.
        // 돌아온 뒤에는 평소와 같은 문구를 쓴다. "서버", "앞 신호" 같은 말은 작업자에게 보이지 않는다.
        val calling = "동료 호출이 시작됐어요. 앱에서 진행 상황을 확인해 주세요."
        assertEquals(calling, recoveredSignalNotice("req-1", "req-1", null, "calling"))
        assertEquals("앱에서 안전 상태를 확인해 주세요.", recoveredSignalNotice("req-1", "req-1", null, "awaiting_worker"))
        // 다른 신호, 이미 괜찮다고 답한 신호, 끝난 사건이면 알림을 다시 띄우지 않는다.
        assertNull(recoveredSignalNotice("req-1", "req-2", null, "calling"))
        assertNull(recoveredSignalNotice("req-1", "req-1", "req-1", "calling"))
        assertNull(recoveredSignalNotice("req-1", "req-1", null, "closed"))
        // 실패 알림과 같은 자리(103)를 소리 없이 바꾼다. 알림이 두 개로 늘지 않는다.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = shadowOf(context.getSystemService(NotificationManager::class.java))
        notifySelfAlert(context, "site-1", "user-1", null, "동료에게 알림이 가지 않았을 수 있어요. 119나 반장님께 직접 연락하세요.", "req-1")
        notifySelfAlert(context, "site-1", "user-1", "incident-1", calling, "req-1", quiet = true)
        val posted = manager.getNotification(103)
        assertEquals(calling, posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(posted.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals(1, manager.allNotifications.size)
    }
}
