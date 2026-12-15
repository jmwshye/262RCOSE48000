package com.safeloop.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/**
 * 동료 긴급 호출 알림. 푸시(PushService)와 폴링(WorkerController)이 같은 알림을 쓴다.
 * 푸시가 오지 않아도 폴링으로 새 호출을 받으면 소리·진동·알림으로 알린다(U3).
 */
object PeerAlert {
    private const val SEEN = "peerAlerted"
    private const val NO_RESPONDER = "noResponderAlerted"
    private fun prefs(context: Context) = context.getSharedPreferences("safeloop", Context.MODE_PRIVATE)

    /** 이 호출을 처음 알리면 기록하고 true. 푸시로 이미 알린 호출을 폴링이 다시 울리지 않게 한다. */
    fun firstTime(context: Context, incidentId: String): Boolean = synchronized(this) {
        val next = rememberAlerted(prefs(context).getString(SEEN, null), incidentId) ?: return false
        prefs(context).edit().putString(SEEN, next).apply()
        true
    }

    /** 이 호출을 이미 알렸는지. 표시는 남기지 않는다. */
    fun alerted(context: Context, incidentId: String): Boolean =
        rememberAlerted(prefs(context).getString(SEEN, null), incidentId) == null

    /** 반장에게 "아무도 수락하지 않았어요"를 띄운 사건으로 남긴다. 폴링이 상황이 바뀐 것을 보면 지운다. */
    fun rememberNoResponder(context: Context, incidentId: String) = synchronized(this) {
        rememberAlerted(prefs(context).getString(NO_RESPONDER, null), incidentId)?.let { prefs(context).edit().putString(NO_RESPONDER, it).apply() }
    }

    /** 누가 수락했거나 사건이 끝나 더는 수락자 없음이 아니면 "아무도 수락하지 않았어요"를 지운다. 수락에는 푸시가 오지 않는다. */
    fun clearNoResponder(context: Context, stillUnanswered: Set<String>) = synchronized(this) {
        val saved = prefs(context).getString(NO_RESPONDER, null)
        val stale = staleAlerts(saved, stillUnanswered)
        if (stale.isEmpty()) return@synchronized
        val nm = context.getSystemService(NotificationManager::class.java)
        stale.forEach { runCatching { nm.cancel(unansweredSlot(it).hashCode()) } }
        prefs(context).edit().putString(NO_RESPONDER, saved?.split(',')?.filter { it.isNotBlank() && it in stillUnanswered }?.joinToString(",")).apply()
    }

    /** 알린 호출이 더 이상 내 응답을 기다리지 않으면(다른 동료 수락·종료·거절) 알림을 지운다. 푸시가 없으면 종료 알림도 오지 않는다. */
    fun clearAnswered(context: Context, stillIncoming: Set<String>) {
        val nm = context.getSystemService(NotificationManager::class.java)
        // 알린 기록(최근 30건)은 다시 울리지 않으려고 남긴다. 그 전부를 폴링마다 지우면 안드로이드가 지우기 요청을 버린다.
        // 그러면 정작 지워야 할 알림이 남으므로, 지금 떠 있는 알림만 지운다.
        val showing = runCatching { nm.activeNotifications.map { it.id }.toSet() }.getOrNull()
        alertsToCancel(prefs(context).getString(SEEN, null), stillIncoming, showing).forEach { runCatching { nm.cancel(it) } }
    }

    /**
     * 긴급 호출 알림을 띄우고 울린다. 알림 번호는 사건마다 하나라 푸시와 폴링이 겹쳐도 알림은 하나다.
     * onScreen이면 앱이 떠 있고 이 호출 화면을 지금 연다. 화면이 상황에 맞는 음성으로 울리므로 여기서는 울리지 않고,
     * 배너·소리·전체 화면 없이 알림 목록에만 둔다. 앱을 나가도 목록에서 다시 열 수 있다.
     */
    fun show(context: Context, site: String, incident: String, recipientId: String?, eventId: String? = null, type: String = "incident_alert", entityId: String? = null, onScreen: Boolean = false) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("alerts", "안전 확인 요청", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
        val id = incident.hashCode()
        val intent = Intent(context, MainActivity::class.java).putExtra("siteId", site).putExtra("callId", incident)
            .putExtra("eventId", eventId).putExtra("recipientId", recipientId).putExtra("notificationType", type).putExtra("entityId", entityId)
            .putExtra("peerAlert", true)
        val open = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val dial = PendingIntent.getActivity(context, id, Intent(context, MainActivity::class.java)
            .setAction("com.safeloop.app.DIAL_119").putExtra("dial119", true).putExtra("recipientId", recipientId).putExtra("siteId", site).putExtra("callId", incident),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, "alerts")
            .setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle("동료 안전 확인 요청")
            .setContentText("본인의 안전을 확보한 뒤 앱에서 동료의 상태를 확인해 주세요.")
            .setContentIntent(open).setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
            .addAction(0, "현장 확인", open).addAction(0, "119 전화 화면", dial).setCategory(NotificationCompat.CATEGORY_ALARM)
        if (onScreen) notification.setSilent(true)
        else {
            notification.setFullScreenIntent(open, true)
            SafetyAlarm.start(context, 10_000, SafetySpeech.PEER_ALERT, owner = peerAlarm(incident))
        }
        runCatching { nm.notify(id, notification.build()) }
    }

    /** 이 사건의 호출 알림이나 "아무도 수락하지 않았어요"가 아직 알림 목록에 떠 있으면 true. */
    fun showingCall(context: Context, incident: String): Boolean {
        val active = runCatching { context.getSystemService(NotificationManager::class.java).activeNotifications.toList() }.getOrDefault(emptyList())
        return active.any { (it.id == incident.hashCode() && it.notification.channelId == "alerts") || it.id == unansweredSlot(incident).hashCode() }
    }

    /**
     * 다른 사람이 확인하러 가면 아직 떠 있는 호출 알림을 소리 없이 바꾼다.
     * 폰을 꺼내 앱을 열지 않아도, 알림만 흘끗 보면 누가 가는지와 할 일이 없다는 걸 안다.
     * 이미 지운 알림은 다시 띄우지 않는다. 울리던 호출 알람도 끈다.
     */
    fun showTaken(context: Context, site: String, incident: String, recipientId: String?, responderName: String?) {
        if (!showingCall(context, incident)) return
        SafetyAlarm.stopFor(peerAlarm(incident))
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("site-updates", "현장 알림", NotificationManager.IMPORTANCE_DEFAULT))
        val id = incident.hashCode()
        val open = PendingIntent.getActivity(context, id, Intent(context, MainActivity::class.java).putExtra("siteId", site).putExtra("callId", incident)
            .putExtra("recipientId", recipientId).putExtra("notificationType", "incident_taken"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, "site-updates")
            .setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle(takenTitle(responderName)).setContentText(TAKEN_TEXT)
            .setContentIntent(open).setAutoCancel(true).setSilent(true)
        runCatching { nm.cancel(unansweredSlot(incident).hashCode()) }
        runCatching { nm.notify(id, notification.build()) }
    }
}

internal fun peerAlarm(incident: String) = "peer:$incident"

internal const val TAKEN_TEXT = "하던 일을 계속하세요."
internal fun takenTitle(responderName: String?) =
    if (responderName.isNullOrBlank()) "다른 동료가 확인하러 가고 있어요" else "$responderName 님이 확인하러 가고 있어요"

/** 서버 사건 상세(`incident`)에서 수락한 사람의 이름. */
internal fun responderName(incident: Map<*, *>?): String? {
    val responder = incident?.get("responderId") as? String ?: return null
    return (incident["recipients"] as? List<*>)?.mapNotNull { it as? Map<*, *> }?.firstOrNull { it["userId"] == responder }?.get("name") as? String
}

/** 나도 불렸고 거절하지 않았는데 다른 사람이 수락한 호출. 호출 알림을 "누가 가고 있어요"로 바꿀 대상이다. */
internal fun callsTakenByOthers(calls: List<WorkerCall>, uid: String): List<WorkerCall> =
    calls.filter { it.stageFor(uid) == CallStage.OTHER_RESPONDER && it.recipients.any { r -> r.id == uid && r.declinedAt == null } }

/** 알린 호출 목록(최근 keep개)에 id를 더한 값. 이미 있으면 null. */
internal fun rememberAlerted(saved: String?, id: String, keep: Int = 30): String? {
    val ids = saved?.split(',')?.filter { it.isNotBlank() }.orEmpty()
    if (id in ids) return null
    return (ids + id).takeLast(keep).joinToString(",")
}

/** 알린 호출 가운데 이제 내 응답을 기다리지 않는 것. */
internal fun staleAlerts(saved: String?, stillIncoming: Set<String>): List<String> =
    saved?.split(',')?.filter { it.isNotBlank() && it !in stillIncoming }.orEmpty()

/** 지울 호출 알림 번호. 떠 있는 알림을 알 수 없으면(showing=null) 알린 호출 전부를 지운다. */
internal fun alertsToCancel(saved: String?, stillIncoming: Set<String>, showing: Set<Int>?): List<Int> =
    staleAlerts(saved, stillIncoming).map { it.hashCode() }.filter { showing == null || it in showing }

/** 내가 초대받았고 아직 아무도 수락하지 않은 호출(3-4). 거절했거나 다른 동료가 수락하면 울리지 않는다. */
internal fun callsToAlert(calls: List<WorkerCall>, uid: String): List<WorkerCall> =
    calls.filter { it.stageFor(uid) == CallStage.INCOMING && it.recipients.any { r -> r.id == uid && r.declinedAt == null } }
