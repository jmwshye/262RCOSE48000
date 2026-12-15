package com.safeloop.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/** 폰이 다시 켜졌을 때 감시가 켜진 채로 꺼졌는지 본다(6편). 서버 퇴근으로 꺼진 감시도 같은 알림 자리를 쓴다. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) MonitoringBoot.notifyIfStopped(context)
    }
}

/**
 * 폰을 껐다 켜면 움직임 감시는 저절로 켜지지 않는다. 감시는 사람이 켜는 기능이고, 부팅 직후에는 위치를 쓰는 감시를 켤 수 없다.
 * 감시가 켜진 채로 꺼졌으면 조용히 두지 않고 알림으로 알린다. 앱을 열면 다시 켜고(U9) 이 알림을 지운다.
 * 긴급 알림이 아니므로 긴급 채널·전체 화면을 쓰지 않는다.
 */
object MonitoringBoot {
    const val NOTIFICATION_ID = 105

    fun notifyIfStopped(context: Context) {
        val p = context.getSharedPreferences("safeloop", Context.MODE_PRIVATE)
        val preview = p.getBoolean("previewMonitoring", false)
        if (!stoppedByReboot(p.getBoolean("monitoring", false), p.getString("deviceState", null), p.getString("attendanceId", null), preview)) return
        notifyStopped(context, bootStoppedTitle(preview), BOOT_STOPPED)
    }

    /**
     * 서버에서 퇴근 처리되어(반장·관리자 처리 포함) 감시가 꺼졌을 때. 앱을 보고 있지 않으면 꺼진 줄 모르므로 알린다(6편).
     * 이 앱에서 직접 퇴근한 경우에는 부르지 않는다. 앱이 떠 있으면 화면에 퇴근 완료와 꺼진 감시가 보이므로 알리지 않는다.
     */
    fun notifyShiftEnded(context: Context, checkedOut: Boolean) {
        if (AppVisibility.visible) return
        notifyStopped(context, bootStoppedTitle(false), if (checkedOut) SHIFT_CHECKED_OUT else SHIFT_MISSING)
    }

    private fun notifyStopped(context: Context, title: String, text: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("account", "로그인·감시 상태", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, NOTIFICATION_ID, Intent(context, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            nm.notify(NOTIFICATION_ID, NotificationCompat.Builder(context, "account").setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
        }
    }

    fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
}

const val BOOT_STOPPED = "폰이 다시 켜져 감시가 멈췄어요. 앱을 열면 다시 켜져요."
const val SHIFT_CHECKED_OUT = "퇴근으로 기록돼 감시를 껐어요."
const val SHIFT_MISSING = "출근 중인 기록이 없어 감시를 껐어요."
/** 체험 모드에서 켠 감시였으면 체험 표시를 붙인다. */
fun bootStoppedTitle(preview: Boolean) = (if (preview) "체험 모드 · " else "") + "움직임 감시가 꺼졌어요"

/** 감시가 켜진 채로 폰이 꺼졌고, 앱을 열면 다시 켤 근무(휴대 중)였는지. 사람이 끈 감시·미휴대·근무 없음이면 알리지 않는다. */
internal fun stoppedByReboot(monitoring: Boolean, deviceState: String?, attendanceId: String?, previewMonitoring: Boolean): Boolean =
    monitoring && shouldRestartMonitoring(deviceState, attendanceId, previewMonitoring, previewMonitoring)
