package com.safeloop.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/**
 * 로그인이 만료되면 감시가 꺼진다. 조용히 꺼지지 않게 알림을 남기고, 로그인 화면에 이유를 보인다(U4).
 * 긴급 알림이 아니므로 긴급 채널·전체 화면을 쓰지 않는다.
 * 토큰 갱신으로 만료 자체를 막는 일은 서버와 요청 형식을 합의한 뒤에 한다.
 */
object SessionExpiry {
    private const val AT = "sessionExpiredAt"
    private const val MONITORING = "sessionExpiredMonitoring"
    const val NOTIFICATION_ID = 104
    private fun prefs(context: Context) = context.getSharedPreferences("safeloop", Context.MODE_PRIVATE)

    /** 지금 감시가 켜져 있는지. 만료 처리로 감시 상태가 지워지기 전에 읽는다. */
    fun monitoring(context: Context): Boolean = prefs(context).getBoolean("monitoring", false)

    fun record(context: Context, wasMonitoring: Boolean = monitoring(context)) {
        val p = prefs(context)
        val monitoring = wasMonitoring || p.getBoolean(MONITORING, false)
        p.edit().putLong(AT, System.currentTimeMillis()).putBoolean(MONITORING, monitoring).apply()
        if (wasMonitoring) notifyStopped(context)
    }

    fun notice(context: Context): String? {
        val p = prefs(context)
        if (p.getLong(AT, 0L) <= 0L) return null
        return expiryNotice(p.getBoolean(MONITORING, false))
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(AT).remove(MONITORING).apply()
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    private fun notifyStopped(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("account", "로그인·감시 상태", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, NOTIFICATION_ID, Intent(context, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            nm.notify(NOTIFICATION_ID, NotificationCompat.Builder(context, "account").setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("움직임 감시가 꺼졌어요").setContentText(EXPIRED_WHILE_MONITORING)
                .setStyle(NotificationCompat.BigTextStyle().bigText(EXPIRED_WHILE_MONITORING)).setContentIntent(open).setAutoCancel(true).build())
        }
    }
}

const val EXPIRED_WHILE_MONITORING = "로그인이 만료되어 움직임 감시가 꺼졌어요. 다시 로그인한 뒤 감시를 켜 주세요."
fun expiryNotice(wasMonitoring: Boolean) = if (wasMonitoring) EXPIRED_WHILE_MONITORING else "로그인이 만료됐어요. 다시 로그인해 주세요."
