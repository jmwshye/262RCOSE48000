package com.safeloop.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

class PushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        val repo = Repository(this)
        if (repo.hasSession) repo.queueRequest("PUT", "/push-devices/${repo.deviceId}", mapOf("fcmToken" to token))
    }
    override fun onMessageReceived(message: RemoteMessage) {
        val site = message.data["siteId"]?.takeIf(::isUuid) ?: return
        val repo = Repository(this)
        if (!pushBelongsTo(message.data["recipientId"], site, repo.currentUser?.uid, repo.siteId)) return
        val type = message.data["type"] ?: return
        val incident = message.data["incidentId"]?.takeIf(::isUuid)
        val eventId = message.data["eventId"] ?: return
        if (type == "incident_alert" && incident != null) {
            repo.queueRequest("PUT", "/incidents/$incident/receipt", mapOf("stage" to "received", "occurredAt" to java.time.Instant.now().toString()), site)
            // 앱이 떠 있고 처음 온 호출이면 화면 쪽에 맡긴다. 화면 쪽이 바로 불러와 호출 화면을 열고 울린다(폴링과 같은 길).
            // 여기서 먼저 "알렸음"으로 표시하면 화면 쪽은 이미 알린 호출로 보고 화면을 열지 않았다.
            // 몇 초 안에 화면 쪽이 알리지 못하면(연결 문제 등) 아래처럼 알림으로 울린다.
            val refresh = AppVisibility.refresh
            if (AppVisibility.visible && refresh != null && !PeerAlert.alerted(this, incident)) {
                val app = applicationContext
                val uid = repo.currentUser?.uid
                val entity = message.data["entityId"]
                val main = Handler(Looper.getMainLooper())
                main.post(refresh)
                main.postDelayed({ if (PeerAlert.firstTime(app, incident)) PeerAlert.show(app, site, incident, uid, eventId, type, entity) }, PUSH_HANDOFF_MS)
                return
            }
            // 푸시마다 울린다(다시 요청도 새 푸시로 온다). 폴링이 같은 호출을 한 번 더 울리지 않게 표시만 남긴다.
            PeerAlert.firstTime(this, incident)
            PeerAlert.show(this, site, incident, repo.currentUser?.uid, eventId, type, message.data["entityId"])
            return
        }
        if (type == "incident_taken" && incident != null) {
            // 호출 알림이 이미 없으면 바꿀 것이 없다. 이름을 묻지 않는다.
            if (!PeerAlert.showingCall(this, incident)) return
            val name = runCatching { runBlocking { withTimeoutOrNull(3_000) { repo.get("/incidents/$incident") } } }.getOrNull()
                ?.let { responderName(it["incident"] as? Map<*, *>) }
            PeerAlert.showTaken(this, site, incident, repo.currentUser?.uid, name)
            if (AppVisibility.visible) AppVisibility.refresh?.let { Handler(Looper.getMainLooper()).post(it) }
            return
        }
        showSiteNotice(this, type, site, incident, eventId, message.data["entityId"], repo.currentUser?.uid, message.data["responderId"])
    }
    private fun isUuid(value: String): Boolean = runCatching { UUID.fromString(value).toString() == value.lowercase() }.getOrDefault(false)
}

/**
 * 할 일이 생기지 않는 소식. 소리·진동 없이 목록에만 둔다. 공사 현장에서는 울릴 때마다 하던 일에서 눈을 돌리게 된다.
 * 동료의 고위험 작업 시작도 그렇다. 그 동료에게 일이 생기면 호출이 따로 크게 울린다.
 */
internal fun infoOnlyPush(type: String) = type == "incident_closed" || type == "high_risk" || type == "high_risk_end" ||
    type == "buddy_changed" || type == "correction_reviewed"

/**
 * 소리 없이 둘 소식. 본인이 괜찮다고 답한 소식은 지금 현장으로 가는 사람만 발걸음을 바꿔야 하므로 그 사람에게만 울린다.
 * 함께 불렸던 나머지 사람은 호출 알림 글만 조용히 바뀐다.
 */
internal fun quietPush(type: String, responderId: String?, uid: String?) =
    infoOnlyPush(type) || (type == "incident_worker_safe" && (responderId == null || responderId != uid))

/**
 * 알림 자리. 같은 일의 새 소식은 앞 알림을 바꿔 목록에 한 칸만 남긴다.
 * 사건 하나(호출 → 본인 응답 → 마무리), 동료의 고위험 작업 하나(시작 → 끝), 확인 요청 하나, 작업자 한 명의 점검 확인 요청 하나.
 * 사건 자리는 PeerAlert와 같아야 호출 알림이 바뀐다.
 * 반장의 현장 확인 소식(늦어짐 → 확인됨)은 사건 자리와 따로 한 칸을 쓴다. 호출 알림은 누가 수락하면 앱이 지우는데, 같은 자리면 이 소식도 같이 지워진다.
 * 반장의 "아무도 수락하지 않았어요"도 따로 한 칸이다. 반장이 호출을 거절했어도 앱이 지우지 않아야 한다. 이 알림이 오면 같은 사건의 호출 알림은 지운다.
 */
internal fun pushSlot(type: String, incident: String?, entity: String?, eventId: String): String = when {
    incident != null && (type == "incident_alert" || type == "incident_worker_safe" || type == "incident_closed") -> incident
    incident != null && (type == "incident_verification_overdue" || type == "incident_observation") -> verifySlot(incident)
    incident != null && type == "incident_unanswered" -> unansweredSlot(incident)
    entity != null && type == "safety_review" -> "review:$entity"
    entity != null && (type == "high_risk" || type == "high_risk_end") -> "high-risk:$entity"
    entity != null && type == "work_prompt" -> promptSlot(entity)
    // 하루에 짝이 여러 번 바뀌어도 내 근무 하나에 한 칸만 둔다(마지막 소식만 의미가 있다).
    entity != null && type == "buddy_changed" -> "buddy:$entity"
    else -> eventId
}

/**
 * 알림 본문. 무엇을 하면 되는지를 쓴다. 이름·위치 같은 개인 정보는 푸시에 싣지 않으므로,
 * 받는 사람 기준의 말(안전 동료, 나에게 맡긴)로 누구 일인지 알 수 있게 한다.
 */
internal fun noticeText(type: String): String = when (type) {
    "incident_unanswered" -> NO_RESPONDER_TEXT
    "incident_alert" -> "본인의 안전을 확보한 뒤 앱에서 동료의 상태를 확인해 주세요."
    "incident_verification_overdue" -> "현장에 간 동료가 아직 상태를 알리지 않았어요. 전화로 확인해 주세요."
    "incident_observation" -> "현장에 간 동료가 본 상태를 알렸어요. 앱에서 확인해 주세요."
    "incident_worker_safe" -> "작업자가 괜찮다고 답했어요. 현장에 가는 중이면 앱에서 확인해 주세요."
    "incident_closed" -> "기록 탭에서 마무리 내용을 볼 수 있어요."
    "work_prompt" -> "앱을 열어 괜찮아요를 눌러 주세요."
    "high_risk" -> "안전 동료가 비계·사다리 같은 고위험 작업을 시작했어요. 따로 할 일은 없어요."
    "high_risk_end" -> "안전 동료가 고위험 작업을 끝냈어요. 따로 할 일은 없어요."
    "safety_review" -> "작업 전 확인에서 '모름'을 고른 작업자가 있어요. 관리자 화면에서 확인해 주세요."
    "risk_action" -> "나에게 조치를 맡긴 위험 요소가 있어요. 신고 탭에서 확인해 주세요."
    "buddy_changed" -> "오늘 탭에서 새 안전 동료를 확인해 주세요."
    "correction_reviewed" -> "눌러서 결과를 확인해 주세요."
    else -> "앱에서 확인해 주세요."
}

internal fun promptSlot(promptId: String) = "prompt:$promptId"
internal fun verifySlot(incident: String) = "verify:$incident"
internal fun unansweredSlot(incident: String) = "unanswered:$incident"

/** 반장에게 다시 울리는 수락자 없음 알림. 호출과 같이 크게 울리고 화면을 켠다. */
internal const val NO_RESPONDER_TEXT = "아직 아무도 확인하러 가지 않았어요. 본인의 안전을 확보한 뒤 직접 확인하거나 사람을 보내 주세요."

/** 긴급 호출 화면으로 넘기지 않는 푸시를 알림으로 띄운다. */
internal fun showSiteNotice(context: Context, type: String, site: String, incident: String?, eventId: String, entityId: String?, uid: String?, responderId: String? = null) {
    val nm = context.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("alerts", "안전 확인 요청", NotificationManager.IMPORTANCE_HIGH))
    nm.createNotificationChannel(NotificationChannel("site-updates", "현장 알림", NotificationManager.IMPORTANCE_DEFAULT))
    val urgent = type == "incident_alert" || type == "incident_unanswered"
    val title = when (type) {
        "incident_alert" -> "동료 안전 확인 요청"
        "incident_unanswered" -> "아무도 수락하지 않았어요"
        "incident_verification_overdue" -> "현장 상태 확인이 늦어지고 있어요"
        "incident_observation" -> "현장 상태가 확인됐어요"
        "incident_worker_safe" -> "작업자가 안전 확인에 응답했어요"
        "incident_closed" -> "긴급 대응이 마무리됐어요"
        "work_prompt" -> "작업 상태를 확인해 주세요"
        "high_risk" -> "동료가 고위험 작업 중이에요"
        "high_risk_end" -> "동료가 고위험 작업을 마쳤어요"
        "safety_review" -> "안전 점검 확인 요청"
        "risk_action" -> "위험 요소 조치 요청"
        "buddy_changed" -> "안전 동료가 바뀌었어요"
        "correction_reviewed" -> "정정 요청 결과가 나왔어요"
        else -> return
    }
    val intent = Intent(context, MainActivity::class.java).putExtra("siteId", site).putExtra("callId", incident)
        .putExtra("eventId", eventId).putExtra("recipientId", uid).putExtra("notificationType", type).putExtra("entityId", entityId)
        .putExtra("peerAlert", urgent)
    val id = pushSlot(type, incident, entityId, eventId).hashCode()
    val pending = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val notification = NotificationCompat.Builder(context, if (urgent) "alerts" else "site-updates")
        .setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle(title)
        .setContentText(noticeText(type))
        .setContentIntent(pending).setPriority(if (urgent) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT).setAutoCancel(true)
    if (urgent) {
        val dial = PendingIntent.getActivity(context, incident?.hashCode() ?: 119, Intent(context, MainActivity::class.java)
            .setAction("com.safeloop.app.DIAL_119").putExtra("dial119", true).putExtra("recipientId", uid).putExtra("siteId", site).putExtra("callId", incident),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        notification.addAction(0, "현장 확인", pending).addAction(0, "119 전화 화면", dial).setFullScreenIntent(pending, true).setCategory(NotificationCompat.CATEGORY_ALARM)
        SafetyAlarm.start(context, 10_000, if (type == "incident_unanswered") SafetySpeech.NO_RESPONDER else SafetySpeech.PEER_ALERT, owner = incident?.let(::peerAlarm))
    } else {
        // 앱이 떠 있으면 새로 불러온 화면에 보이므로 울리지 않는다. 할 일이 없는 소식은 앱이 안 보여도 울리지 않는다.
        if (AppVisibility.visible || quietPush(type, responderId, uid)) notification.setSilent(true)
        // 같은 사건의 호출 알람이 아직 울리면 끈다. 호출 알림 자리를 이 소식이 바꾼다.
        if (incident != null && (type == "incident_worker_safe" || type == "incident_closed")) SafetyAlarm.stopFor(peerAlarm(incident))
        if (AppVisibility.visible) AppVisibility.refresh?.let { Handler(Looper.getMainLooper()).post(it) }
    }
    // 사건이 마무리되면 "현장 상태 확인이 늦어지고 있어요"·"현장 상태가 확인됐어요"는 지난 소식이다. 마무리 알림 하나만 남긴다.
    if (type == "incident_closed" && incident != null) runCatching { nm.cancel(verifySlot(incident).hashCode()) }
    if (incident != null) when (type) {
        // 같은 사건의 "동료 안전 확인 요청"과 "아무도 수락하지 않았어요"가 함께 남지 않게 한다.
        "incident_unanswered" -> { runCatching { nm.cancel(incident.hashCode()) }; PeerAlert.rememberNoResponder(context, incident) }
        // 본인이 괜찮다고 답했거나 사건이 끝나면 "아무도 수락하지 않았어요"는 지난 소식이다.
        "incident_worker_safe", "incident_closed" -> runCatching { nm.cancel(unansweredSlot(incident).hashCode()) }
    }
    runCatching { nm.notify(id, notification.build()) }
}
