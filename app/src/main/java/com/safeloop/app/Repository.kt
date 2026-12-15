package com.safeloop.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

class Repository(context: Context) {
    private val context = context.applicationContext
    private val sessions = NestSessionStore(this.context)
    val prefs = this.context.getSharedPreferences("safeloop", Context.MODE_PRIVATE)
    private val http get() = NestHttp(serverUrl, BuildConfig.DEBUG)
    /** 개발 빌드에서만 앱을 다시 만들지 않고 서버 주소를 바꿀 수 있다. 정식 빌드는 빌드할 때 정한 주소만 쓴다. */
    var serverUrl: String
        get() = prefs.getString("apiUrlOverride", null)?.takeIf { BuildConfig.DEBUG } ?: BuildConfig.API_BASE_URL
        set(value) { check(BuildConfig.DEBUG && !hasSession); prefs.edit().putString("apiUrlOverride", value).commit() }
    val currentUser: SessionUser? get() = sessions.read()?.user
    val hasSession: Boolean get() = currentUser != null
    internal val sessionId: String? get() = sessions.read()?.id
    internal val identity: OfflineIdentity get() = sessions.read().let { OfflineIdentity(it?.user?.uid, it?.id, siteId) }
    var siteId: String
        get() = prefs.getString("nestSiteId", "") ?: ""
        set(value) { prefs.edit().putString("nestSiteId", value).commit() }
    val deviceId: String get() = deviceIdFor(currentUser?.uid ?: error("로그인한 계정을 확인해 주세요."))
    private fun deviceIdFor(userId: String): String = synchronized(deviceLock) {
        val installation = prefs.getString("nestInstallationId", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("nestInstallationId", it).commit()
        }
        pushDeviceId(installation, userId)
    }
    suspend fun signIn(email: String, password: String) {
        val result = json("POST", "/auth/login", mapOf("email" to email, "password" to password), authenticated = false)
        val user = result["user"] as? Map<*, *> ?: error("로그인 응답을 확인해 주세요.")
        val newSession = NestSession(SessionUser(user["id"] as String, user["name"] as String, user["email"] as String), result["accessToken"] as String, Instant.parse(result["expiresAt"] as String).toEpochMilli(), UUID.randomUUID().toString())
        withContext(Dispatchers.IO) { clearLocal(); sessions.save(newSession) }
    }
    suspend fun signUp(email: String, password: String, name: String) {
        json("POST", "/auth/signup", mapOf("email" to email, "password" to password, "name" to name), authenticated = false)
        signIn(email, password)
    }
    suspend fun logout() {
        val ending = sessions.read()
        if (ending == null) { withContext(NonCancellable + Dispatchers.IO) { clearLocal() }; return }
        try { json("DELETE", "/push-devices/${deviceIdFor(ending.user.uid)}", expected = OfflineIdentity(ending.user.uid, ending.id, siteId)) }
        catch (_: IOException) { /* Local logout must work while offline. */ }
        finally { withContext(NonCancellable + Dispatchers.IO) { clearLocal(ending.token) } }
    }
    private fun clearLocal(expectedToken: String? = null): Boolean {
        if (!sessions.clear(expectedToken)) return false
        context.getSystemService(android.app.NotificationManager::class.java).cancelAll()
        context.stopService(Intent(context, SafetyService::class.java))
        WorkManager.getInstance(context).cancelAllWorkByTag(queueTag)
        BleBeacon.stop(context)
        prefs.edit().remove("nestSiteId").remove("localCallId").remove("localAlert").remove("ackAlert")
            .remove("attendanceId").remove("pendingSignal").remove("signalFailed").remove("signalSession").remove("signalSite").remove("signalAt")
            .remove("signalReply").remove("signalReplySent").remove("signalPressure").remove("highRiskTask").remove(PendingInput.DEVICE).remove(PendingInput.ANSWER)
            .putBoolean("monitoring", false).commit()
        for (folder in listOf("nest-media", "verification")) java.io.File(context.cacheDir, folder).deleteRecursively()
        // 지금 하는 작업 말하기 녹음은 이 계정·현장의 것이므로 로그아웃·계정 만료 때 함께 지운다.
        runCatching { TaskVoiceVault(context).wipe() }
        return true
    }
    suspend fun request(method: String, path: String, body: Map<String, Any?>? = null): Map<String, Any?> = json(method, path, body)
    suspend fun get(path: String): Map<String, Any?> = request("GET", path)
    private suspend fun json(method: String, path: String, body: Map<String, Any?>? = null, authenticated: Boolean = true, expected: OfflineIdentity? = null): Map<String, Any?> {
        val boundIdentity = expected ?: if (authenticated) identity else null
        val bytes = body?.let { JSONObject(it).toString().toByteArray(Charsets.UTF_8) }
        val result = send(method, path, bytes, "application/json; charset=utf-8", authenticated, boundIdentity)
        if (result.bytes.isEmpty()) return emptyMap()
        try { return jsonMap(JSONObject(String(result.bytes, Charsets.UTF_8))) }
        catch (error: Exception) { throw IOException("받은 내용을 읽지 못했어요. 잠시 뒤 다시 시도해 주세요.", error) }
    }
    private suspend fun send(method: String, path: String, body: ByteArray? = null, contentType: String? = null, authenticated: Boolean = true, expected: OfflineIdentity? = if (authenticated) identity else null): HttpPayload = withContext(Dispatchers.IO) {
        val session = if (authenticated) sessions.read() ?: throw ApiException(401, "UNAUTHORIZED", "다시 로그인해 주세요.") else null
        if (expected != null && !expected.matches(OfflineIdentity(session?.user?.uid, session?.id, siteId))) throw ApiException(403, "SESSION_CHANGED", "계정이나 현장이 바뀌어 이전 작업을 취소했어요.")
        val token = session?.token
        val response = http.execute(method, path, token, contentType, body)
        if (expected != null && !expected.matches(identity)) throw ApiException(403, "SESSION_CHANGED", "계정이나 현장이 바뀌어 이전 응답을 취소했어요.")
        if (response.status !in 200..299) {
            if (response.status == 401 && token != null) {
                // 서버가 로그인을 받지 않으면(만료·폐기) 감시가 꺼진다. 지우기 전에 감시 중이었는지 읽어 알린다(U4).
                val monitoring = SessionExpiry.monitoring(context)
                if (clearLocal(token)) SessionExpiry.record(context, monitoring)
            }
            val json = runCatching { JSONObject(String(response.bytes, Charsets.UTF_8)) }.getOrNull()
            val error = json?.optJSONObject("error")
            val message = error?.optString("message")?.takeIf { it.isNotBlank() }
                ?: json?.optString("message")?.takeIf { it.isNotBlank() }
                ?: if (response.status == 401) "다시 로그인해 주세요." else "요청을 처리하지 못했어요. 잠시 뒤 다시 시도해 주세요."
            throw ApiException(response.status, error?.optString("code")?.takeIf { it.isNotBlank() } ?: "HTTP_${response.status}", message)
        }
        response
    }
    suspend fun registerDevice(token: String) { request("PUT", "/push-devices/$deviceId", mapOf("fcmToken" to token)) }
    suspend fun upload(bitmap: Bitmap, purpose: String): String {
        require(purpose in setOf("ppe", "risk_before", "risk_after", "incident_scene"))
        val expected = identity
        val selectedSite = siteId.also { require(it.isNotBlank()) { "현장에 먼저 연결해 주세요." } }
        return withContext(Dispatchers.IO) {
            val jpeg = ByteArrayOutputStream().apply { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, this)) }.toByteArray()
            require(jpeg.size <= 5 * 1024 * 1024) { "사진 크기를 5 MiB 이하로 줄여 주세요." }
            val boundary = "SafeLoop${UUID.randomUUID()}"
            val multipart = ByteArrayOutputStream().apply {
                write("--$boundary\r\nContent-Disposition: form-data; name=\"purpose\"\r\n\r\n$purpose\r\n--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"photo.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n".toByteArray())
                write(jpeg); write("\r\n--$boundary--\r\n".toByteArray())
            }.toByteArray()
            val response = send("POST", "/sites/$selectedSite/photos", multipart, "multipart/form-data; boundary=$boundary", expected = expected)
            JSONObject(String(response.bytes, Charsets.UTF_8)).getJSONObject("photo").getString("id")
        }
    }
    /** 얼굴을 가리기 전 원본을 같은 사진 기록에 붙인다. 올린 사람만 볼 수 있다. */
    suspend fun uploadOriginal(photoId: String, bitmap: Bitmap) {
        val expected = identity
        val selectedSite = siteId.also { require(it.isNotBlank()) { "현장에 먼저 연결해 주세요." } }
        withContext(Dispatchers.IO) {
            val jpeg = ByteArrayOutputStream().apply { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, this)) }.toByteArray()
            require(jpeg.size <= 5 * 1024 * 1024) { "사진 크기를 5 MiB 이하로 줄여 주세요." }
            val boundary = "SafeLoop${UUID.randomUUID()}"
            val multipart = ByteArrayOutputStream().apply {
                write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"original.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n".toByteArray())
                write(jpeg); write("\r\n--$boundary--\r\n".toByteArray())
            }.toByteArray()
            send("PUT", "/sites/$selectedSite/photos/$photoId/original", multipart, "multipart/form-data; boundary=$boundary", expected = expected)
        }
    }
    suspend fun photo(photoId: String): ByteArray {
        UUID.fromString(photoId)
        return send("GET", "/sites/$siteId/photos/$photoId").bytes
    }
    suspend fun report(path: String): ByteArray = send("GET", path).bytes
    internal suspend fun queuedRequest(expected: OfflineIdentity, method: String, path: String, body: Map<String, Any?>) = json(method, path, body, expected = expected)

    /** Queue only explicit idempotent operations; keep the exact body and login/site that created them. */
    fun queueStatuses() = WorkManager.getInstance(context).getWorkInfosByTagFlow(queueTag)
    fun pendingTag() = "nest-pending:${sessionId}:${siteId}"
    fun queueRequest(method: String, path: String, body: Map<String, Any?>, site: String = siteId) {
        val session = sessions.read() ?: return
        enqueueCommand(OfflineIdentity(session.user.uid, session.id, site), method, path, body)
    }

    private fun enqueueCommand(expected: OfflineIdentity, method: String, path: String, body: Map<String, Any?>, signalId: String? = null) {
        require(method == "PUT" || (method == "POST" && body["requestId"] is String))
        val data = workDataOf("method" to method, "path" to path, "site" to expected.siteId, "uid" to expected.userId,
            "session" to expected.sessionId, "body" to JSONObject(body).toString(), "signalReplyId" to signalId)
        val builder = OneTimeWorkRequestBuilder<CommandWorker>().setInputData(data)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS).addTag(queueTag)
            .addTag("nest-pending:${expected.sessionId}:${expected.siteId}")
        // The foreground sender gets the first attempt. WorkManager covers interruption and retries.
        if (signalId != null) builder.setInitialDelay(3, TimeUnit.SECONDS)
        val work = builder.build()
        val manager = WorkManager.getInstance(context)
        if (signalId == null) manager.enqueue(work)
        else manager.enqueueUniqueWork("signal-reply:$signalId", ExistingWorkPolicy.KEEP, work)
    }
    fun scheduleSignalRecovery(requestId: String) {
        val session = sessions.read() ?: return
        val work = OneTimeWorkRequestBuilder<SignalRecoveryWorker>()
            .setInputData(workDataOf("requestId" to requestId, "uid" to session.user.uid, "session" to session.id, "site" to siteId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(3, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .addTag(queueTag).build()
        WorkManager.getInstance(context).enqueueUniqueWork("signal:$requestId", ExistingWorkPolicy.KEEP, work)
    }

    internal suspend fun recoverSignal(requestId: String, expected: OfflineIdentity): String? {
        if (!isCurrentSignal(requestId, expected)) return null
        prefs.getString("localCallId", null)?.let { id ->
            sendSignalReply(requestId, id, expected)
            sendSignalPressure(requestId, id, expected)
            return id
        }
        val saved = prefs.getString("pendingSignal", null)?.let(::JSONObject) ?: return null
        if (saved.optString("requestId") != requestId) return null
        val body = jsonMap(saved).toMutableMap()
        if (body["detectedAt"] == null) prefs.getLong("signalAt",0L).takeIf { it > 0 }?.let {
            body["detectedAt"] = Instant.ofEpochMilli(it).toString()
        }
        val result = queuedRequest(expected, "POST", "/incidents", body)
        val incident = result["incident"] as? Map<*, *> ?: throw IOException("사건 응답이 비어 있어요.")
        val id = incident["id"] as? String ?: throw IOException("사건 번호를 확인할 수 없어요.")
        val notice = synchronized(signalLock) {
            if (isCurrentSignal(requestId, expected) && prefs.getString("localCallId", null) == null) {
                prefs.edit().putString("localCallId",id).remove("pendingSignal").remove("signalFailed").commit()
                // 연결이 돌아와 보냈으면 "아직 보내지 못했어요" 알림을 지금 서버 상태로 바꾼다(5편).
                recoveredSignalNotice(requestId, prefs.getString("localAlert", null), prefs.getString("ackAlert", null), incident["status"] as? String)
            } else null
        }
        // 가는 동료가 건물 안에서 거리를 잴 수 있게 이 폰이 블루투스 신호를 낸다(권한·블루투스가 없으면 건너뛴다).
        BleBeacon.start(context, id)
        notice?.let { notifySelfAlert(context, expected.siteId, expected.userId, id, it, requestId, quiet = true, shownInApp = true) }
        sendSignalReply(requestId, id, expected)
        sendSignalPressure(requestId, id, expected)
        return id
    }

    private fun isCurrentSignal(id: String, expected: OfflineIdentity) =
        expected.matches(identity) && prefs.getString("localAlert", null) == id &&
            prefs.getString("signalSession", null) == expected.sessionId && prefs.getString("signalSite", null) == expected.siteId

    internal fun sensorCheck(): LocalSensorCheck? {
        val id = prefs.getString("localAlert", null) ?: return null
        if (!isCurrentSignal(id, identity)) return null
        val at = prefs.getLong("signalAt", 0L)
        if (at <= 0) return null
        return LocalSensorCheck(id, at, prefs.getString("localCallId", null),
            prefs.getString("signalReply", null)?.let { JSONObject(it).getString("response") },
            prefs.getBoolean("signalReplySent", false), prefs.getBoolean("signalFailed", false))
    }

    internal fun saveSignalReply(id: String, response: String, now: Long): Boolean {
        synchronized(signalLock) {
            val check = sensorCheck()?.takeIf { it.id == id } ?: return false
            if (!check.canAnswer(now)) return false
            val body = mapOf("requestId" to UUID.randomUUID().toString(), "response" to response)
            if (!prefs.edit().putString("signalReply", JSONObject(body).toString()).commit()) return false
        }
        scheduleSignalRecovery(id)
        return true
    }

    private suspend fun sendSignalReply(signalId: String, callId: String, expected: OfflineIdentity) {
        val path = "/incidents/$callId/worker-response"
        val body = synchronized(signalLock) {
            if (!isCurrentSignal(signalId, expected) || prefs.getBoolean("signalReplySent", false)) return
            val reply = prefs.getString("signalReply", null)?.let { jsonMap(JSONObject(it)) } ?: return
            enqueueCommand(expected, "PUT", path, reply, signalId)
            reply
        }
        try {
            queuedRequest(expected, "PUT", path, body)
            finishSignalReply(signalId, expected, sent = true)
        } catch (_: IOException) {
            // The same idempotent response is already queued for delivery.
        }
    }

    /**
     * 사고 뒤 기압(SafetyService가 감지 때 저장한 몸체)을 사건에 붙인다. 기록·시험용이라 줄에 넣지 않고 한 번 보낸다.
     * 사건이 어느 길(서비스·Worker·앱)로 만들어져도 여기를 지나므로 빠지지 않는다. 실패해도 호출에는 영향이 없다.
     */
    private suspend fun sendSignalPressure(signalId: String, callId: String, expected: OfflineIdentity) {
        val body = synchronized(signalLock) {
            if (!isCurrentSignal(signalId, expected)) return
            prefs.getString("signalPressure", null)?.let { jsonMap(JSONObject(it)) } ?: return
        }
        try {
            queuedRequest(expected, "PUT", "/incidents/$callId/pressure", body)
            synchronized(signalLock) { if (isCurrentSignal(signalId, expected)) prefs.edit().remove("signalPressure").apply() }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { }
    }

    internal fun finishSignalReply(id: String, expected: OfflineIdentity, sent: Boolean) = synchronized(signalLock) {
        if (!isCurrentSignal(id, expected) || prefs.getBoolean("signalReplySent", false)) return
        val edit = prefs.edit().putBoolean("signalReplySent", sent).putBoolean("signalFailed", !sent)
        if (sent && sensorCheck()?.reply == "okay") edit.putLong("safeAnswerAt", System.currentTimeMillis())
        edit.apply()
    }

    internal fun signalReplyDelivered(id: String, expected: OfflineIdentity) =
        isCurrentSignal(id, expected) && prefs.getBoolean("signalReplySent", false)
    companion object {
        private val deviceLock = Any()
        internal val signalLock = Any()
        private const val queueTag = "nest-offline-commands"
    }
}

internal fun jsonMap(json: JSONObject): Map<String, Any?> = json.keys().asSequence().associateWith { jsonValue(json.get(it)) }
private fun jsonValue(value: Any?): Any? = when (value) {
    JSONObject.NULL -> null
    is JSONObject -> jsonMap(value)
    is JSONArray -> (0 until value.length()).map { jsonValue(value.get(it)) }
    else -> value
}

class CommandWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repo = Repository(applicationContext)
        val expected = OfflineIdentity(inputData.getString("uid"), inputData.getString("session"), inputData.getString("site"))
        val method = inputData.getString("method") ?: return Result.failure()
        val path = inputData.getString("path") ?: return Result.failure()
        val signalId = inputData.getString("signalReplyId")
        if (signalId != null && repo.signalReplyDelivered(signalId, expected)) return Result.success()
        val body = try { jsonMap(JSONObject(inputData.getString("body") ?: "{}")) } catch (_: org.json.JSONException) { return Result.failure() }
        val result = if (expected.matches(repo.identity)) send(repo, expected, method, path, body, signalId) else Result.failure()
        // 보냈거나 더 보낼 수 없으면 이 폰에만 보이던 대기 입력을 지운다. 그 뒤로는 서버 값이 기준이다.
        if (result !is Result.Retry) PendingInput.settle(applicationContext, path, body)
        return result
    }

    private suspend fun send(repo: Repository, expected: OfflineIdentity, method: String, path: String, body: Map<String, Any?>, signalId: String?): Result {
        return try {
            try {
                repo.queuedRequest(expected, method, path, body)
            } catch(error: ApiException) {
                val expiredIncidentDial = method == "PUT" && path.startsWith("/incidents/") && path.endsWith("/dial-intent")
                    && error.code == "INCIDENT_STATE_CONFLICT" && !expected.siteId.isNullOrBlank()
                if (!expiredIncidentDial) throw error
                // Opening 119 after a case was closed is a site event, not part of its closed history.
                repo.queuedRequest(expected, "POST", "/sites/${expected.siteId}/dial-intents", body)
            }
            signalId?.let { repo.finishSignalReply(it, expected, sent = true) }
            Result.success()
        } catch (error: ApiException) {
            if (error.retryable && runAttemptCount < 8) return Result.retry()
            signalId?.let { repo.finishSignalReply(it, expected, sent = false) }
            Result.failure()
        } catch (_: IOException) {
            if (runAttemptCount < 8) return Result.retry()
            signalId?.let { repo.finishSignalReply(it, expected, sent = false) }
            Result.failure()
        } catch (_: IllegalArgumentException) { Result.failure() }
    }
}


class SignalRecoveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repo = Repository(applicationContext)
        val expected = OfflineIdentity(inputData.getString("uid"),inputData.getString("session"),inputData.getString("site"))
        val requestId = inputData.getString("requestId") ?: return Result.failure()
        return try {
            repo.recoverSignal(requestId, expected)
            Result.success()
        } catch (error: ApiException) {
            if (error.retryable) Result.retry() else Result.failure()
        } catch (_: IOException) { Result.retry() }
    }
}
