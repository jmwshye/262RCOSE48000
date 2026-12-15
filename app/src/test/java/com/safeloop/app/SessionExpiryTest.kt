package com.safeloop.app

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
class SessionExpiryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notifications get() = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications

    @Test fun expiryWhileMonitoringLeavesNotificationAndReason() {
        SessionExpiry.record(context, wasMonitoring = true)
        assertEquals(EXPIRED_WHILE_MONITORING, SessionExpiry.notice(context))
        val posted = notifications.single()
        assertEquals("움직임 감시가 꺼졌어요", posted.extras.getString("android.title"))
        // 긴급 알림이 아니다: 긴급 채널·전체 화면을 쓰지 않는다.
        assertEquals("account", posted.channelId)
        assertNull(posted.fullScreenIntent)
        // 다시 로그인하면 지운다.
        SessionExpiry.clear(context)
        assertNull(SessionExpiry.notice(context))
        assertTrue(notifications.isEmpty())
    }

    @Test fun expiryWithoutMonitoringOnlyExplains() {
        SessionExpiry.record(context, wasMonitoring = false)
        assertEquals("로그인이 만료됐어요. 다시 로그인해 주세요.", SessionExpiry.notice(context))
        assertTrue(notifications.isEmpty())
    }
}
