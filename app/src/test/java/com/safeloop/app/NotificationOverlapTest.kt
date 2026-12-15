package com.safeloop.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 앱이 같은 내용을 화면에 띄우고 있으면 알림은 배너·소리 없이 목록에만 둔다. 앱이 안 보이면 지금처럼 울린다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationOverlapTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager get() = shadowOf(context.getSystemService(NotificationManager::class.java))
    private val Notification.silent get() = group == NotificationCompat.GROUP_KEY_SILENT

    @After fun reset() {
        AppVisibility.visible = false
        context.getSharedPreferences("safeloop", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSystemService(NotificationManager::class.java).cancelAll()
    }

    @Test fun loudOnlyWhenTheScreenDoesNotShowItAlready() {
        assertTrue(alertsLoudly(appVisible = false, shownInApp = true))
        assertTrue(alertsLoudly(appVisible = false, shownInApp = false))
        assertTrue(alertsLoudly(appVisible = true, shownInApp = false))
        assertFalse(alertsLoudly(appVisible = true, shownInApp = true))
    }

    @Test fun oneSoundPerImpactUnlessTheServerAnswersLate() {
        assertTrue(quietFollowUp(800))
        assertTrue(quietFollowUp(SELF_FOLLOW_UP_QUIET_MS - 1))
        assertFalse(quietFollowUp(SELF_FOLLOW_UP_QUIET_MS))
        assertFalse(quietFollowUp(-1))
    }

    @Test fun peerCallOpenedOnScreenStaysInTheListWithoutBanner() {
        // 1번 사진: 호출 화면 위에 같은 내용의 배너가 덮였다. 화면을 여는 경우 배너·전체 화면 없이 목록에만 둔다.
        PeerAlert.show(context, "site-1", "incident-1", "user-b", onScreen = true)
        val posted = manager.allNotifications.single()
        assertTrue(posted.silent)
        assertNull(posted.fullScreenIntent)
        assertEquals("동료 안전 확인 요청", posted.extras.getString("android.title"))
    }

    @Test fun pushHandoffChecksWithoutMarking() {
        assertFalse(PeerAlert.alerted(context, "incident-2"))
        assertFalse(PeerAlert.alerted(context, "incident-2"))
        assertTrue(PeerAlert.firstTime(context, "incident-2"))
        assertTrue(PeerAlert.alerted(context, "incident-2"))
    }

    @Test fun selfAlertIsQuietWhileTheAppShowsTheSameState() {
        // 9편: "수락한 동료가 없어요" 화면 위에 "앱에서 안전 상태를 확인해 주세요" 배너가 남았다.
        AppVisibility.visible = true
        notifySelfAlert(context, "site-1", "user-a", "incident-1", "앱에서 안전 상태를 확인해 주세요.", "req-1", shownInApp = true)
        val quiet = manager.allNotifications.single()
        assertTrue(quiet.silent)
        assertNull(quiet.fullScreenIntent)
        // 감지 순간처럼 앱 화면에 아직 아무것도 없으면 앱이 떠 있어도 울린다.
        notifySelfAlert(context, "site-1", "user-a", null, "움직임 변화가 감지됐어요. 괜찮으세요?", "req-2")
        val loud = manager.allNotifications.single()
        assertFalse(loud.silent)
        assertNotNull(loud.fullScreenIntent)
    }

    @Test fun selfAlertRingsAsBeforeWhenTheAppIsNotVisible() {
        notifySelfAlert(context, "site-1", "user-a", null, "동료에게 알림이 가지 않았을 수 있어요. 119나 반장님께 직접 연락하세요.", "req-1", shownInApp = true)
        val posted = manager.allNotifications.single()
        assertFalse(posted.silent)
        assertNotNull(posted.fullScreenIntent)
    }

    @Test fun serverCheckoutNoticeSkippedWhileTheAppIsVisible() {
        // 앱이 떠 있으면 화면에 퇴근 완료와 꺼진 감시가 보인다.
        AppVisibility.visible = true
        MonitoringBoot.notifyShiftEnded(context, checkedOut = true)
        assertTrue(manager.allNotifications.isEmpty())
        AppVisibility.visible = false
        MonitoringBoot.notifyShiftEnded(context, checkedOut = true)
        assertEquals(SHIFT_CHECKED_OUT, manager.allNotifications.single().extras.getCharSequence("android.text").toString())
    }

    @Test fun slotsFollowTheSameThing() {
        assertEquals("incident-1", pushSlot("incident_closed", "incident-1", null, "event-1"))
        assertEquals("incident-1", pushSlot("incident_worker_safe", "incident-1", null, "event-1"))
        // 반장이 할 일은 사건 알림과 따로 남긴다. 호출 알림은 수락자가 생기면 앱이 지우기 때문이다.
        // 다만 "늦어지고 있어요"와 "확인됐어요"는 한 칸을 나눠 써서, 확인된 뒤에 늦어진다는 알림이 남지 않는다.
        assertEquals(verifySlot("incident-1"), pushSlot("incident_observation", "incident-1", null, "event-1"))
        assertEquals(verifySlot("incident-1"), pushSlot("incident_verification_overdue", "incident-1", null, "event-2"))
        assertNotEquals("incident-1", verifySlot("incident-1"))
        // 같은 작업자의 점검을 다시 저장해도 반장 알림은 한 칸
        assertEquals(pushSlot("safety_review", null, "shift-1", "event-1"), pushSlot("safety_review", null, "shift-1", "event-2"))
        assertNotEquals(pushSlot("safety_review", null, "shift-1", "event-1"), pushSlot("safety_review", null, "shift-2", "event-1"))
        assertEquals(pushSlot("high_risk", null, "shift-1", "event-1"), pushSlot("high_risk_end", null, "shift-1", "event-2"))
        assertEquals(promptSlot("prompt-1"), pushSlot("work_prompt", null, "prompt-1", "event-1"))
        assertEquals("event-1", pushSlot("risk_action", null, "risk-1", "event-1"))
    }

    @Test fun peerHighRiskEndQuietlyReplacesTheStart() {
        // 동료의 고위험 작업 시작은 할 일이 없는 소식이라 울리지 않는다. 끝나면 같은 자리를 바꿔 "작업 중" 알림이 남지 않는다.
        showSiteNotice(context, "high_risk", "site-1", null, "event-1", "shift-1", "user-b")
        assertTrue(manager.allNotifications.single().silent)
        showSiteNotice(context, "high_risk_end", "site-1", null, "event-2", "shift-1", "user-b")
        val end = manager.allNotifications.single()
        assertTrue(end.silent)
        assertEquals("동료가 고위험 작업을 마쳤어요", end.extras.getString("android.title"))
    }

    @Test fun oneCallKeepsOneNoticeUpToDate() {
        // 울림 소리 없이 띄운 호출 알림(시험에서 알람을 켜지 않으려고)을 뒤 소식이 같은 자리에서 바꾼다.
        PeerAlert.show(context, "site-1", "incident-3", "user-b", onScreen = true)
        // 함께 불렸지만 가고 있지 않은 사람은 알림 글만 조용히 바뀐다.
        showSiteNotice(context, "incident_worker_safe", "site-1", "incident-3", "event-3", null, "user-b", responderId = "user-c")
        val others = manager.allNotifications.single()
        assertEquals("작업자가 안전 확인에 응답했어요", others.extras.getString("android.title"))
        assertTrue(others.silent)
        // 가고 있는 사람은 발걸음을 바꿀 소식이라 한 번 울린다. 전체 화면은 아니다.
        showSiteNotice(context, "incident_worker_safe", "site-1", "incident-3", "event-3", null, "user-b", responderId = "user-b")
        val safe = manager.allNotifications.single()
        assertFalse(safe.silent)
        assertNull(safe.fullScreenIntent)
        showSiteNotice(context, "incident_closed", "site-1", "incident-3", "event-4", null, "user-b")
        val closed = manager.allNotifications.single()
        assertTrue(closed.silent)
        assertEquals("긴급 대응이 마무리됐어요", closed.extras.getString("android.title"))
    }

    @Test fun noticesThatNeedActionStillRing() {
        showSiteNotice(context, "risk_action", "site-1", null, "event-5", "risk-1", "user-b")
        showSiteNotice(context, "work_prompt", "site-1", null, "event-6", "prompt-1", "user-b")
        showSiteNotice(context, "incident_verification_overdue", "site-1", "incident-4", "event-7", null, "user-f")
        assertEquals(3, manager.allNotifications.size)
        assertTrue(manager.allNotifications.none { it.silent })
        // 앱이 떠 있으면 새로 불러온 화면이 보여 주므로 조용히 둔다.
        AppVisibility.visible = true
        showSiteNotice(context, "safety_review", "site-1", null, "event-8", "shift-2", "user-f")
        assertEquals(1, manager.allNotifications.count { it.silent })
    }

    /** 체험 충격 한 번에 알림은 한 칸. 감시 서비스가 103을 바꾸므로 앱은 따로 내지 않는다. 체험 버튼으로 시작한 호출은 앱이 낸다. */
    @Test fun previewSensorCallKeepsOneNotice() {
        assertNull(previewExpiryNotice(listOf("sensor"), "sensor"))
        assertEquals("button", previewExpiryNotice(listOf("button"), "sensor"))
        assertEquals("button", previewExpiryNotice(listOf("button"), null))
        assertEquals("button", previewExpiryNotice(listOf("sensor", "button"), "sensor"))
    }

    /** 반장 폰: 사건 하나에 "늦어지고 있어요" → "확인됐어요" → "마무리됐어요"가 와도 마지막엔 마무리 알림 한 칸만 남는다. */
    @Test fun foremanKeepsOneNoticePerIncident() {
        AppVisibility.visible = false
        showSiteNotice(context, "incident_verification_overdue", "site-1", "incident-1", "event-1", null, "foreman-1")
        showSiteNotice(context, "incident_observation", "site-1", "incident-1", "event-2", null, "foreman-1")
        assertEquals(1, manager.allNotifications.size)
        assertEquals("현장 상태가 확인됐어요", manager.allNotifications.single().extras.getCharSequence("android.title").toString())
        showSiteNotice(context, "incident_closed", "site-1", "incident-1", "event-3", null, "foreman-1")
        assertEquals("긴급 대응이 마무리됐어요", manager.allNotifications.single().extras.getCharSequence("android.title").toString())
    }

    /**
     * 반장 폰: 아무도 수락하지 않으면 "아무도 수락하지 않았어요"가 호출처럼 크게 울리고 화면을 켠다.
     * 같은 사건의 호출 알림은 지워 한 개만 남고, 1분마다 다시 와도 한 개다.
     */
    @Test fun foremanHearsNoResponderLoudlyAsOneNotice() {
        AppVisibility.visible = false
        PeerAlert.show(context, "site-1", "incident-1", "foreman-1", onScreen = true)
        showSiteNotice(context, "incident_unanswered", "site-1", "incident-1", "event-1", null, "foreman-1")
        val first = manager.allNotifications.single()
        assertEquals("아무도 수락하지 않았어요", first.extras.getCharSequence("android.title").toString())
        assertEquals(NO_RESPONDER_TEXT, first.extras.getCharSequence("android.text").toString())
        assertFalse(first.silent)
        assertNotNull(first.fullScreenIntent)
        showSiteNotice(context, "incident_unanswered", "site-1", "incident-1", "event-2", null, "foreman-1")
        assertEquals(1, manager.allNotifications.size)
        // 반장이 호출을 거절해 호출 알림을 지울 때도 이 알림은 남는다.
        PeerAlert.clearAnswered(context, emptySet())
        assertEquals("아무도 수락하지 않았어요", manager.allNotifications.single().extras.getCharSequence("android.title").toString())
        // 본인이 괜찮다고 답하면 지난 소식이 된다.
        showSiteNotice(context, "incident_worker_safe", "site-1", "incident-1", "event-3", null, "foreman-1")
        assertEquals("작업자가 안전 확인에 응답했어요", manager.allNotifications.single().extras.getCharSequence("android.title").toString())
    }

    /** 다른 동료가 수락하거나 끝난 호출 알림은 지우고, 아직 내 응답을 기다리는 호출 알림은 남긴다. */
    @Test fun clearAnsweredRemovesOnlyFinishedCalls() {
        AppVisibility.visible = false
        PeerAlert.firstTime(context, "incident-1")
        PeerAlert.firstTime(context, "incident-2")
        PeerAlert.show(context, "site-1", "incident-1", "me", onScreen = true)
        PeerAlert.show(context, "site-1", "incident-2", "me", onScreen = true)
        PeerAlert.clearAnswered(context, setOf("incident-2"))
        assertEquals(listOf("incident-2".hashCode()), context.getSystemService(NotificationManager::class.java).activeNotifications.map { it.id })
        // 다시 불러도 남은 알림은 그대로다.
        PeerAlert.clearAnswered(context, setOf("incident-2"))
        assertEquals(1, context.getSystemService(NotificationManager::class.java).activeNotifications.size)
    }

    /** 누가 수락하면 푸시가 오지 않는다. 폴링에서 더는 수락자 없음이 아니면 지운다. 다른 사건 알림은 그대로. */
    @Test fun noResponderNoticeClearsOnceSomeoneAccepts() {
        AppVisibility.visible = false
        showSiteNotice(context, "incident_unanswered", "site-1", "incident-1", "event-1", null, "foreman-1")
        showSiteNotice(context, "incident_unanswered", "site-1", "incident-2", "event-2", null, "foreman-1")
        assertEquals(2, manager.allNotifications.size)
        PeerAlert.clearNoResponder(context, setOf("incident-1", "incident-2"))
        assertEquals(2, manager.allNotifications.size)
        PeerAlert.clearNoResponder(context, setOf("incident-2"))
        assertEquals(1, manager.allNotifications.size)
        assertEquals(unansweredSlot("incident-2"), pushSlot("incident_unanswered", "incident-2", null, "event-9"))
        assertNotEquals("incident-2", unansweredSlot("incident-2"))
        showSiteNotice(context, "incident_closed", "site-1", "incident-2", "event-3", null, "foreman-1")
        assertEquals("긴급 대응이 마무리됐어요", manager.allNotifications.single().extras.getCharSequence("android.title").toString())
    }

    /** 다른 사람이 수락하면 아직 떠 있는 호출 알림만 소리 없이 "누가 가고 있어요"로 바꾼다. 지운 알림은 다시 띄우지 않는다. */
    @Test fun takenQuietlyReplacesOnlyAStillShowingCall() {
        PeerAlert.show(context, "site-1", "incident-5", "user-c", onScreen = true)
        PeerAlert.showTaken(context, "site-1", "incident-5", "user-c", "가짜 동료")
        val taken = manager.allNotifications.single()
        assertTrue(taken.silent)
        assertNull(taken.fullScreenIntent)
        assertEquals("가짜 동료 님이 확인하러 가고 있어요", taken.extras.getCharSequence("android.title").toString())
        assertEquals(TAKEN_TEXT, taken.extras.getCharSequence("android.text").toString())
        // 폴링이 다시 와도 이미 바꾼 알림을 또 띄우지 않는다.
        assertFalse(PeerAlert.showingCall(context, "incident-5"))
        context.getSystemService(NotificationManager::class.java).cancelAll()
        PeerAlert.showTaken(context, "site-1", "incident-5", "user-c", "가짜 동료")
        assertTrue(manager.allNotifications.isEmpty())
        // 반장의 "아무도 수락하지 않았어요"도 같은 소식으로 바꾼다. 한 칸만 남는다.
        showSiteNotice(context, "incident_unanswered", "site-1", "incident-6", "event-1", null, "foreman-1")
        PeerAlert.showTaken(context, "site-1", "incident-6", "foreman-1", null)
        val foreman = manager.allNotifications.single()
        assertTrue(foreman.silent)
        assertEquals("다른 동료가 확인하러 가고 있어요", foreman.extras.getCharSequence("android.title").toString())
    }

    /** 반장 폰: 같은 작업자가 점검을 다시 저장해 확인 요청이 또 와도 한 칸. 다른 작업자는 따로. */
    @Test fun foremanKeepsOneReviewPerWorker() {
        AppVisibility.visible = false
        showSiteNotice(context, "safety_review", "site-1", null, "event-1", "shift-1", "foreman-1")
        showSiteNotice(context, "safety_review", "site-1", null, "event-2", "shift-1", "foreman-1")
        assertEquals(1, manager.allNotifications.size)
        showSiteNotice(context, "safety_review", "site-1", null, "event-3", "shift-2", "foreman-1")
        assertEquals(2, manager.allNotifications.size)
    }
}
