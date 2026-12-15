package com.safeloop.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/**
 * 넘어짐 신호를 받은 본인에게 보이는 알림(103).
 * 본인 확인 단계에서는 화면 전체로 띄우고, 동료 호출로 넘어가면 같은 알림을 조용히 바꿔
 * 앱 화면 위를 계속 덮지 않게 한다. 119 전화 화면 버튼은 단계와 관계없이 남긴다.
 */
object SelfAlert {
    const val ID = 103

    fun show(context: Context, call: String?, siteId: String, uid: String?, title: String, body: String, localId: String? = null, urgent: Boolean) {
        val intent = Intent(context, MainActivity::class.java).putExtra("alert", true).putExtra("callId", call).putExtra("localAlert", localId).putExtra("siteId", siteId).putExtra("recipientId", uid)
        val open = PendingIntent.getActivity(context, 3, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val dial = PendingIntent.getActivity(context, 119, Intent(context, MainActivity::class.java).putExtra("dial119", true)
            .putExtra("siteId", siteId).putExtra("recipientId", uid).putExtra("callId", call), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(context, "alerts").setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title).setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body)).setContentIntent(open)
            .addAction(0, "상태 확인", open).addAction(0, "119 전화 화면", dial).setCategory(NotificationCompat.CATEGORY_ALARM).setAutoCancel(true)
        if (urgent) builder.setFullScreenIntent(open, true).setPriority(NotificationCompat.PRIORITY_HIGH)
        else builder.setOnlyAlertOnce(true).setSilent(true).setPriority(NotificationCompat.PRIORITY_DEFAULT)
        runCatching { context.getSystemService(NotificationManager::class.java).notify(ID, builder.build()) }
    }

    /** 호출 단계로 넘어간 뒤 알림 문구. 본인 확인 단계(self)나 끝난 사건이면 바꾸지 않는다. */
    fun stageText(c: WorkerCall): Pair<String, String>? =
        if (c.stage == "self" || c.status == "closed") null else callingHeadline(c, preview = false)
}
