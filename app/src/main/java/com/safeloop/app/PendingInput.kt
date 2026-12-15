package com.safeloop.app

import android.content.Context

/**
 * 연결이 끊겨 서버에 아직 못 보낸 본인 입력. 대기열(CommandWorker)이 연결되면 보내고, 끝나면 지운다.
 * 그 사이 새로 받은 서버 값이 이 폰에서 한 입력을 덮지 않게, 화면은 이 폰의 값을 보인다.
 * - 미휴대(U5): 감시는 이미 꺼졌는데 서버와 화면이 "휴대 중"으로 남지 않게 한다.
 * - 본인 응답(U6): "괜찮아요"·"도움이 필요해요"를 버리지 않고 연결되면 보낸다.
 */
object PendingInput {
    const val DEVICE = "pendingDeviceState"
    const val ANSWER = "pendingWorkerResponse"
    private fun prefs(context: Context) = context.getSharedPreferences("safeloop", Context.MODE_PRIVATE)

    /** 대기열 요청이 끝났다(보냈거나 더 보낼 수 없다). 그 요청의 대기 입력이면 지운다. 더 새 입력이면 두고 간다. */
    fun settle(context: Context, path: String, body: Map<String, Any?>) {
        val p = prefs(context)
        val edit = p.edit()
        if (deviceSettledBy(p.getString(DEVICE, null), path, body)) edit.remove(DEVICE)
        if (answerSettledBy(p.getString(ANSWER, null), path, body)) edit.remove(ANSWER)
        edit.apply()
    }
}

internal fun pendingDevice(attendanceId: String, state: String, observedAt: String) = "$attendanceId|$state|$observedAt"

/** 오늘 근무에 남은 미전송 휴대 상태. 다른 날 근무 것이면 무시한다. */
internal fun pendingDeviceState(saved: String?, attendanceId: String?): String? {
    val parts = saved?.split('|') ?: return null
    if (parts.size != 3 || attendanceId == null || parts[0] != attendanceId) return null
    return parts[1].takeIf { it in setOf("carried", "not_carried") }
}

internal fun deviceSettledBy(saved: String?, path: String, body: Map<String, Any?>): Boolean {
    val parts = saved?.split('|') ?: return false
    return parts.size == 3 && path == "/attendances/${parts[0]}/device-status" && body["observedAt"] == parts[2]
}

internal fun pendingAnswer(callId: String, response: String, requestId: String, at: Long) = "$callId|$response|$requestId|$at"

private class SavedAnswer(val callId: String, val response: String, val requestId: String, val at: Long)

private fun savedAnswer(saved: String?): SavedAnswer? {
    val parts = saved?.split('|') ?: return null
    if (parts.size != 4 || parts[1] !in setOf("okay", "help_needed")) return null
    return SavedAnswer(parts[0], parts[1], parts[2], parts[3].toLongOrNull() ?: return null)
}

internal fun answerSettledBy(saved: String?, path: String, body: Map<String, Any?>): Boolean {
    val answer = savedAnswer(saved) ?: return false
    return path == "/incidents/${answer.callId}/worker-response" && body["requestId"] == answer.requestId
}

/** 서버가 아직 본인 응답을 모르는 호출에 이 폰에서 한 응답을 얹는다. 끝난 호출과 서버가 이미 받은 응답은 그대로 둔다. */
internal fun withPendingAnswer(calls: List<WorkerCall>, saved: String?): List<WorkerCall> {
    val answer = savedAnswer(saved) ?: return calls
    return calls.map { call ->
        if (call.id != answer.callId || call.status == "closed" || call.workerResponse != null) call
        else call.answeredOffline(answer.response, answer.at)
    }
}

/**
 * 이 폰에만 저장한 본인 응답. 본인 확인 화면(3-1)은 닫고, 전송 대기임을 표시한다.
 * 도움 요청은 연결됐을 때처럼 동료 호출 화면(3-3)으로 넘긴다. 서버도 15초 안에 답이 없으면 동료를 부른다.
 */
internal fun WorkerCall.answeredOffline(response: String, at: Long) =
    copy(workerResponse = response, respondedAt = at, responsePending = true, stage = if (response == "help_needed") "peer" else stage)
