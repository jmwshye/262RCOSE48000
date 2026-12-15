package com.safeloop.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MonitoringBootTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = context.getSharedPreferences("safeloop", Context.MODE_PRIVATE)
    private val notifications get() = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications

    @After fun reset() { prefs.edit().clear().commit(); MonitoringBoot.clear(context) }

    private fun saved(monitoring: Boolean, device: String = "carried", shift: String? = "shift-1", preview: Boolean = false) =
        prefs.edit().putBoolean("monitoring", monitoring).putString("deviceState", device).putString("attendanceId", shift).putBoolean("previewMonitoring", preview).commit()

    @Test fun rebootWhileMonitoringLeavesNotification() {
        // 6편: 폰을 껐다 켜면 감시가 꺼진 채로 있는데 작업자는 알 수 없었다.
        saved(monitoring = true)
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        val posted = notifications.single()
        assertEquals("움직임 감시가 꺼졌어요", posted.extras.getString("android.title"))
        assertEquals(BOOT_STOPPED, posted.extras.getCharSequence("android.text").toString())
        // 긴급 알림이 아니다: 긴급 채널·전체 화면을 쓰지 않는다.
        assertEquals("account", posted.channelId)
        assertNull(posted.fullScreenIntent)
        // 앱이 감시를 다시 켜거나 켜지 않기로 하면 지운다.
        MonitoringBoot.clear(context)
        assertTrue(notifications.isEmpty())
    }

    @Test fun noNotificationWhenMonitoringWasOffOrCannotRestart() {
        // 사람이 끈 감시, 미휴대, 근무 없음이면 알리지 않는다. 부팅이 아닌 방송도 무시한다.
        saved(monitoring = false)
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        saved(monitoring = true, device = "not_carried")
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        saved(monitoring = true, shift = null)
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        saved(monitoring = true)
        BootReceiver().onReceive(context, Intent(Intent.ACTION_TIME_CHANGED))
        assertTrue(notifications.isEmpty())
    }

    @Test fun previewMonitoringIsMarked() {
        // 체험 모드는 항상 표시한다.
        saved(monitoring = true, shift = "work-1", preview = true)
        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals("체험 모드 · 움직임 감시가 꺼졌어요", notifications.single().extras.getString("android.title"))
    }

    @Test fun serverCheckoutLeavesNotification() {
        // 6편: 서버에서 퇴근 처리되어 감시가 꺼져도 앱을 보고 있지 않으면 알 수 없었다.
        MonitoringBoot.notifyShiftEnded(context, checkedOut = true)
        val posted = notifications.single()
        assertEquals("움직임 감시가 꺼졌어요", posted.extras.getString("android.title"))
        assertEquals(SHIFT_CHECKED_OUT, posted.extras.getCharSequence("android.text").toString())
        assertEquals("account", posted.channelId)
        assertNull(posted.fullScreenIntent)
        // 근무 기록이 없어진 경우는 퇴근이라고 쓰지 않는다. 같은 자리를 바꿔 알림이 늘지 않는다.
        MonitoringBoot.notifyShiftEnded(context, checkedOut = false)
        assertEquals(SHIFT_MISSING, notifications.single().extras.getCharSequence("android.text").toString())
    }
}
