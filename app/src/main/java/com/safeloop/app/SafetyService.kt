package com.safeloop.app

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.*
import android.location.Location
import android.location.LocationManager
import android.os.*
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.math.sqrt

class SafetyService : Service(), SensorEventListener {
    private lateinit var sensors: SensorManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val detector = MotionDetector(enhancedRules = true)
    private val gravity = DoubleArray(3)
    private val samples = ArrayDeque<Pair<Long, Double>>()
    private val pressure = ArrayDeque<Pair<Long, Float>>()
    private var raw = false
    private var settlingUntil = 0L
    private var lastSampleAt = 0L
    private var lastPeakLogAt = 0L
    private var lastPressureLogAt = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var monitorSession: String? = null
    private var monitorSite = ""
    private var monitorUid: String? = null
    /** 서버에 닿지 못한 신호를 서비스가 직접 다시 보내는 작업. 하나만 돈다 */
    private var signalRetry: Job? = null
    private val prefs by lazy { getSharedPreferences("safeloop", MODE_PRIVATE) }
    /** 감시 중 받은 가장 새 위치. 충격 신호에 넣는다. 다른 앱이 위치를 받지 않아도 사건 위치가 비지 않게 한다(U12). */
    @Volatile private var lastFix: Location? = null
    private var locations: LocationManager? = null
    private val locationListener = LocationListenerCompat { lastFix = it }
    /** 충격 앞뒤를 다시 보기 위한 센서 값. v1 판정과 감지 시험 기록에 쓴다. */
    private val trace = SensorTrace()
    private var screenWatched = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trace.add(SystemClock.elapsedRealtime(), SensorTrace.SCREEN, if (intent.action == Intent.ACTION_SCREEN_ON) 1.0 else 0.0)
        }
    }
    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("monitor", "안전 감시 상태", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("alerts", "안전 확인 요청", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
        // 감시가 다시 켜졌으니 "재부팅으로 감시가 꺼졌어요" 알림은 지운다(6편).
        nm.cancel(MonitoringBoot.NOTIFICATION_ID)
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 2, Intent(this, SafetyService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val preview = prefs.getBoolean("previewMonitoring", false)
        val canShare = !preview && hasLocationPermission()
        val notification = NotificationCompat.Builder(this, "monitor").setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(monitoringTitle(prefs.getBoolean("previewMonitoring", false)))
            .setContentText(if (canShare) "출근 중 최근 위치를 현장 반장이 도면에서 봐요." else "휴대폰을 몸에 휴대하세요.")
            .setOngoing(true).setContentIntent(open).addAction(0, "감시 종료", stop).build()
        // 위치 유형은 위치 권한이 있고 앱이 앞에 있을 때만 켤 수 있다. 시스템이 뒤에서 다시 켤 때 막히면 위치 없이 감시한다.
        var shareLocation = false
        if (Build.VERSION.SDK_INT >= 29) {
            val motionType = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            if (canShare) {
                shareLocation = runCatching {
                    startForeground(101, notification, motionType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                }.isSuccess
            }
            if (!shareLocation) startForeground(101, notification, motionType)
        } else {
            startForeground(101, notification)
            shareLocation = canShare
        }
        val repo = Repository(this)
        monitorSession = repo.sessionId
        monitorSite = repo.siteId
        monitorUid = repo.currentUser?.uid
        if (!prefs.getBoolean("previewMonitoring", false) && (monitorSession == null || monitorSite.isBlank())) {
            notifySelf(null, "현장에 로그인한 뒤 감시를 시작해 주세요."); stopSelf(); return
        }
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensor == null) { notifySelf(null, "가속도 센서가 없어 감시를 시작할 수 없어요."); stopSelf(); return }
        raw = sensor.type == Sensor.TYPE_ACCELEROMETER
        settlingUntil = SystemClock.elapsedRealtime() + 2000
        if (!sensors.registerListener(this, sensor, 20000)) { notifySelf(null, "움직임 센서를 켜지 못했어요."); stopSelf(); return }
        sensors.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        // v1 판정: 자유낙하는 중력 포함 가속도로, 주머니 속은 근접·밝기로, 손에 들고 있었는지는 화면 켜짐으로 본다.
        if (!raw) sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(this, it, 20000) }
        sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let { trace.proximityMaxCm = it.maximumRange.toDouble(); sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        sensors.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        trace.add(SystemClock.elapsedRealtime(), SensorTrace.SCREEN, if (getSystemService(PowerManager::class.java).isInteractive) 1.0 else 0.0)
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        screenWatched = true
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SafeLoop:MotionMonitoring").apply { acquire() }
        prefs.edit().putBoolean("monitoring", true).apply()
        prefs.registerOnSharedPreferenceChangeListener(safeAnswer)
        if (!preview) {
            if (shareLocation) watchLocation()
            scope.launch { heartbeat(shareLocation) }
            // 서비스가 다시 켜졌을 때 이 근무의 못 보낸 신호가 남아 있으면 이어서 다시 보낸다.
            pendingSignalFor(prefs, monitorSession, monitorSite)?.takeIf { it.isNotBlank() }?.let(::retrySignal)
        }
    }

    /** 감시하는 동안 30초 남짓마다 위치를 받아 둔다. 신호를 보낼 때 위치를 새로 기다리지 않는다. 전송을 늦추지 않기 위해서다. */
    private fun watchLocation() {
        if (!hasLocationPermission()) return
        val manager = getSystemService(LocationManager::class.java) ?: return
        val provider = locationProviders(Build.VERSION.SDK_INT).firstOrNull { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) } ?: return
        val request = LocationRequestCompat.Builder(10_000).setMinUpdateIntervalMillis(5_000).setQuality(LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY).build()
        try { LocationManagerCompat.requestLocationUpdates(manager, provider, request, locationListener, Looper.getMainLooper()); locations = manager }
        catch (_: SecurityException) { } catch (_: IllegalArgumentException) { }
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED


    private suspend fun heartbeat(shareLocation: Boolean) {
        val repo = Repository(this)
        while (scope.isActive) {
            if (repo.sessionId != monitorSession || repo.siteId != monitorSite) { stopSelf(); return }
            try {
                val attendance = repo.get("/attendances/today?siteId=$monitorSite")["attendance"] as? Map<*, *>
                if (attendance == null || attendance["checkedOutAt"] != null) { MonitoringBoot.notifyShiftEnded(this, attendance != null); stopSelf(); return }
                val id = attendance["id"] as String
                val observed = prefs.getString("deviceState", null)
                if (id == prefs.getString("attendanceId", null) && observed in setOf("carried", "not_carried")) {
                    val body = mutableMapOf<String, Any?>("state" to observed)
                    if (shareLocation && observed == "carried") body["location"] = lastLocation(30_000)
                    body["observedAt"] = serverInstantNow()
                    repo.request("PUT", "/attendances/$id/device-status", body)
                }
            } catch (error: ApiException) {
                if (error.code == "SHIFT_NOT_ACTIVE") { MonitoringBoot.notifyShiftEnded(this, true); stopSelf(); return }
                if (error.status == 401 || error.status == 403) { stopSelf(); return }
            } catch (_: IOException) { /* A missed heartbeat expires on the server; it is never replayed as a fresh reading. */ }
            delay(30_000)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") stopSelf()
        // 앱 프로세스가 죽으면 시스템이 감시를 다시 켠다(U9). 사람이 끈 감시(stopSelf·stopService)는 다시 켜지 않는다.
        return START_STICKY
    }
    override fun onSensorChanged(event: SensorEvent) {
        val now = SystemClock.elapsedRealtime()
        // 센서가 잰 시각. 화면 작업으로 값이 몰려 와도 이 시각으로 판단한다.
        val at = event.timestamp / 1_000_000
        when (event.sensor.type) {
            Sensor.TYPE_PRESSURE -> {
                pressure.addLast(now to event.values[0])
                while (pressure.isNotEmpty() && now - pressure.first().first > 20_000) pressure.removeFirst()
                trace.add(at, SensorTrace.PRESSURE, event.values[0].toDouble())
                if (BuildConfig.DEBUG && now - lastPressureLogAt >= PressureLog.INTERVAL_MS) { lastPressureLogAt = now; logPressure(now) }
                return
            }
            Sensor.TYPE_PROXIMITY -> { trace.add(at, SensorTrace.PROXIMITY, event.values[0].toDouble()); return }
            Sensor.TYPE_LIGHT -> { trace.add(at, SensorTrace.LIGHT, event.values[0].toDouble()); return }
            Sensor.TYPE_ACCELEROMETER -> {
                val x = event.values[0].toDouble()
                val y = event.values[1].toDouble()
                val z = event.values[2].toDouble()
                trace.add(at, SensorTrace.RAW, x, y, z)
                detector.recordRaw(at, x, y, z)
                if (!raw) return
            }
        }
        val v = DoubleArray(3) { i -> val value = event.values[i].toDouble(); if (raw) { gravity[i] = 0.8 * gravity[i] + 0.2 * value; value - gravity[i] } else value }
        if (now < settlingUntil || v.any { !it.isFinite() }) return
        trace.add(at, SensorTrace.LINEAR, v[0], v[1], v[2])
        val accelerationG = sqrt(v.sumOf { it * it }) / 9.80665
        if (now - lastSampleAt >= 50) { samples.addLast(now to accelerationG); lastSampleAt = now }
        while (samples.isNotEmpty() && (now - samples.first().first > 15000 || samples.size > 300)) samples.removeFirst()
        val wasTracking = detector.tracking
        val lastWindow = detector.lastWindow
        val lastImpact = detector.lastImpactAt
        val detected = detector.sample(at, v[0], v[1], v[2])
        // 충격 관찰이 끝나면 해당 구간의 센서로 v1 판정을 계산한다.
        val assessment = if (detector.lastImpactAt != lastImpact) FallAssessment.of(trace, detector.lastImpactAt, at) else null
        if (assessment != null && TraceStore.enabled(this)) saveTrace(detected, at, assessment)
        if (BuildConfig.DEBUG) {
            if (accelerationG >= 1.5 && now - lastPeakLogAt >= 300) { lastPeakLogAt = now; android.util.Log.d("SafetyMotion", "peak %.1fG".format(java.util.Locale.ROOT, accelerationG)) }
            if (!wasTracking && detector.tracking) android.util.Log.d("SafetyMotion", "impact %.1fG, watching %dms".format(java.util.Locale.ROOT, accelerationG, MotionDetector.WATCH_MS))
            if (detector.lastWindow != lastWindow) android.util.Log.d("SafetyMotion", detector.lastWindow.orEmpty())
            if (assessment != null) android.util.Log.d("SafetyMotion", "v1 ${assessment.toJson()}")
        }
        if (!detected) return
        val detectedAt = Instant.now()
        val localId = UUID.randomUUID().toString()
        // 충격 뒤 기압(경보가 울리는 자리의 높이). 충격 전 값은 넣지 않는다. 기록·시험용이고 호출과 따로 보낸다(Repository.sendSignalPressure).
        // 감지는 충격 뒤 WATCH_MS가 지나야 끝나므로, 센서 시각의 차이로 충격 시각을 이 시계(elapsedRealtime)로 옮긴다.
        val impactAt = now - (at - detector.lastImpactAt)
        val impactPressure = if (Features.BAROMETER_RECORD) Barometer.afterImpact(pressure.toList(), impactAt) else null
        synchronized(Repository.signalLock) {
            val attendanceId = prefs.getString("attendanceId", null)
            pendingSignalFor(prefs, monitorSession, monitorSite)?.let { realert(it, detectedAt.toEpochMilli()); return }
            // v1 판정은 휴대폰에 저장하고, 확인 화면은 서버 등록 전에 열 수 있다.
            prefs.edit().putString("localAlert", localId).remove("localCallId").remove("pendingSignal").remove("signalFailed")
                .remove("signalReply").remove("signalReplySent")
                .putString("signalPressure", impactPressure?.let { org.json.JSONObject(it.body(Barometer.wallClock(it.at))).toString() })
                .putLong("signalAt", detectedAt.toEpochMilli()).putString("signalSession", monitorSession)
                .putString("signalSite", monitorSite).putString("signalAttendance", attendanceId)
                .putString("lastAssessment", assessment?.toJson()?.put("alert", localId)?.toString()).apply()
        }
        SafetyAlarm.start(this, voice = SafetySpeech.SELF_CHECK)
        if (prefs.getBoolean("previewMonitoring", false)) {
            prefs.edit().putLong("previewSignalAt", System.currentTimeMillis()).putString("previewSignalId", localId)
                .putFloat("previewSignalPeak", detector.lastDetectedPeakG.toFloat()).putFloat("previewSignalDrop", altitudeDropMeters(pressure.toList(), now)?.toFloat() ?: 0f)
                .putString("previewSignalAssessment", assessment?.detail).apply()
            // 체험은 앱이 같은 화면을 바로 띄운다(previewSignalId).
            notifySelf(null, "움직임 변화가 감지됐어요. 15초 안에 확인해 주세요. · 체험 모드", localId, shownInApp = true)
            scope.launch { delay(15000); if (prefs.getString("ackAlert", null) != localId) { notifySelf(null, "체험: 실제라면 지금 동료를 불러요.", localId, shownInApp = true); SafetyAlarm.beacon(this@SafetyService, voice = SafetySpeech.CALLING) } }
            return
        }
        val window = samples.map { (at, g) -> mapOf("offsetMs" to (at - now).toInt(), "accelerationG" to g.coerceIn(0.0, 1000.0)) }
        val peakG = detector.lastDetectedPeakG.coerceIn(0.0, 1000.0)
        notifySelf(null, "움직임 변화가 감지됐어요. 괜찮으세요?", localId)
        scope.launch { reportSignal(localId, detectedAt, peakG, window) }
    }

    private suspend fun reportSignal(requestId: String, detectedAt: Instant, peakG: Double?, window: List<Map<String, Any>>) {
        val repo = Repository(this)
        val expected = repo.identity
        if (expected.sessionId != monitorSession || expected.siteId != monitorSite) return
        val body = mutableMapOf<String, Any?>("siteId" to monitorSite, "requestId" to requestId, "source" to "abnormal_movement", "detectedAt" to detectedAt.toString(), "sensorWindow" to window)
        prefs.getString("signalAttendance", null)?.let { body["attendanceId"] = it }
        peakG?.let { body["peakG"] = it }
        lastLocation(120_000, detectedAt.toEpochMilli())?.let { body["location"] = it }
        synchronized(Repository.signalLock) {
            if (prefs.getString("localAlert", null) != requestId || !expected.matches(repo.identity)) return
            prefs.edit().putString("pendingSignal", org.json.JSONObject(body).toString()).commit()
        }
        repo.scheduleSignalRecovery(requestId)
        // Network retry reuses this exact requestId/body. Server owns the 15/30 second timers.
        for (attempt in 0..1) {
            if (repo.sessionId != monitorSession || repo.siteId != monitorSite) return
            try {
                val id = repo.recoverSignal(requestId, expected)
                if (id != null) return
                break
            }
            catch (error: ApiException) { if (!error.retryable) break }
            catch (_: IOException) { }
            if (attempt == 0) delay(1000)
        }
        val (failed, alarm) = synchronized(Repository.signalLock) {
            val unresolved = prefs.getString("localAlert", null) == requestId &&
                prefs.getString("pendingSignal", null) != null && prefs.getString("localCallId", null) == null && expected.matches(repo.identity)
            // 이미 괜찮다고 답했으면 실패 화면(3-8)을 띄우지 않는다. 다시 보내기는 계속한다(답은 사건이 생기면 보낸다).
            val loud = alarmOnSignalFailure(requestId, prefs.getString("ackAlert", null), signalReplyOf(prefs))
            if (unresolved && loud) prefs.edit().putBoolean("signalFailed", true).apply()
            unresolved to loud
        }
        if (failed) {
            // 실패는 새 소식이라 울린다. 앱이 떠 있으면 앱이 연결 실패 화면(3-8)을 띄운다(signalFailed).
            if (alarm) notifySelf(null, "동료에게 알림이 가지 않았을 수 있어요. 119나 반장님께 직접 연락하세요.", requestId, shownInApp = true)
            retrySignal(requestId)
        }
    }

    /**
     * 서버에 닿지 못한 신호를 감시 서비스가 직접 계속 다시 보낸다(SignalRetry.WINDOW_MS 동안).
     * WorkManager 재전송은 휴대폰이 인터넷을 '확인된' 망으로 볼 때만 돌아서, 로그인 화면이 있는 와이파이나 막힌 망에서는 멈출 수 있다.
     * 같은 requestId와 몸체로 보내므로 WorkManager·앱의 '다시 시도'와 겹쳐도 사건은 하나다.
     */
    private fun retrySignal(requestId: String) {
        if (signalRetry?.isActive == true) return
        val expected = OfflineIdentity(monitorUid, monitorSession, monitorSite)
        signalRetry = scope.launch {
            val repo = Repository(this@SafetyService)
            val until = SystemClock.elapsedRealtime() + SignalRetry.WINDOW_MS
            var attempt = 0
            while (SystemClock.elapsedRealtime() < until) {
                delay(SignalRetry.delayMs(attempt++))
                if (!signalUnresolved(requestId, expected, repo)) return@launch
                try {
                    // 닿으면 recoverSignal이 실패 알림을 지금 서버 상태 문구로 바꾼다(recoveredSignalNotice).
                    repo.recoverSignal(requestId, expected)
                    return@launch
                } catch (e: CancellationException) { throw e }
                catch (error: ApiException) { if (!error.retryable) return@launch }
                catch (_: IOException) { }
            }
        }
    }

    private fun signalUnresolved(requestId: String, expected: OfflineIdentity, repo: Repository) = synchronized(Repository.signalLock) {
        prefs.getString("localAlert", null) == requestId && prefs.getString("pendingSignal", null) != null &&
            prefs.getString("localCallId", null) == null && expected.matches(repo.identity)
    }

    /** 개발용 빌드의 기압 높이 시험 기록(PressureLog). 역할을 고른 폰에서만 남긴다. */
    private fun logPressure(now: Long) {
        if (PressureLog.role(this) == null) return
        val reading = Barometer.summarize(pressure.filter { now - it.first <= PressureLog.WINDOW_MS }) ?: return
        scope.launch { runCatching { PressureLog.record(this@SafetyService, "log", reading) } }
    }

    /**
     * 앞 신호를 아직 서버에 보내지 못했는데 다시 충격이 왔다. 무시하지 않는다(U7).
     * 다시 울리고 알리며, 앞 신호를 곧바로 다시 보낸다. 새 충격은 따로 보내지 않고 앞 신호가 서버에 닿으면 그 호출로 대응한다.
     */
    private fun realert(requestId: String, at: Long) {
        SafetyAlarm.start(this, voice = SafetySpeech.SELF_CHECK)
        val failed = prefs.getBoolean("signalFailed", false)
        // 앞 신호에 "괜찮아요"라고 답했어도 새 충격에는 답하지 않았다. 아직 보내지 못한 답은 지우고 15초 확인을 다시 연다.
        val edit = prefs.edit().remove("ackAlert").remove("signalFailed")
        if (!prefs.getBoolean("signalReplySent", false)) edit.remove("signalReply").putLong("signalAt", at)
        edit.commit()
        // 이미 전송에 실패한 신호면 실패 화면(3-8)을 다시 띄운다. 값을 지웠다가 다시 켜야 앱이 바뀐 것을 안다.
        if (failed) prefs.edit().putBoolean("signalFailed", true).apply()
        notifySelf(null, if (failed) "움직임 변화가 다시 감지됐어요. 아직 동료에게 알리지 못했어요. 119나 반장님께 직접 연락하세요."
            else "움직임 변화가 다시 감지됐어요. 괜찮으세요?", requestId, shownInApp = failed)
        if (requestId.isBlank()) return
        // 보내기에 성공하면 recoverSignal이 알림을 서버 상태에 맞게 바꾼다(5편). 실패하면 위 알림을 그대로 둔다.
        scope.launch {
            try { Repository(this@SafetyService).recoverSignal(requestId, OfflineIdentity(monitorUid, monitorSession, monitorSite)) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
        // 다시 보내기 작업이 이미 끝났으면(30분 지남) 새로 시작한다.
        retrySignal(requestId)
    }

    /** 감지 시험 기록: 충격 10초 전부터 관찰이 끝난 지금까지. 파일 쓰기는 화면 스레드 밖에서 한다. */
    private fun saveTrace(detected: Boolean, at: Long, assessment: FallAssessment) {
        val impact = detector.lastImpactAt
        val samples = trace.window(impact - 10_000, at)
        val highRisk = prefs.getString("highRiskTask", null) != null
        val meta = linkedMapOf("detected" to detected.toString(), "highRisk" to highRisk.toString(), "proximityMaxCm" to (trace.proximityMaxCm?.toString() ?: ""),
            "window" to detector.lastWindow.orEmpty(), "kind" to assessment.kind.name, "assessment" to assessment.toJson().toString(), "device" to Build.MODEL)
        scope.launch { runCatching { TraceStore.save(this@SafetyService, TraceFile.encode(meta, samples, impact)) } }
    }

    private fun lastLocation(maxAgeMs: Long, atMs: Long = System.currentTimeMillis()): Map<String, Any>? {
        if (!hasLocationPermission()) return null
        return try {
            val manager = getSystemService(LocationManager::class.java)
            val elapsedNow = SystemClock.elapsedRealtimeNanos()
            val wallNow = System.currentTimeMillis()
            val fix = (listOfNotNull(lastFix) + manager.getProviders(true).mapNotNull { manager.getLastKnownLocation(it) })
                .filter { it.hasAccuracy() && it.accuracy.isFinite() && it.accuracy in 0f..100_000f && it.latitude.isFinite() && it.longitude.isFinite() && it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 }
                .map { it to wallNow - (elapsedNow - it.elapsedRealtimeNanos) / 1_000_000 }
                .filter { (_, capturedAt) -> atMs - capturedAt in 0..maxAgeMs }
                .minWithOrNull(compareBy({ it.first.accuracy + (atMs - it.second) / 1000.0 }, { -it.second })) ?: return null
            mapOf("latitude" to fix.first.latitude, "longitude" to fix.first.longitude,
                "accuracyMeters" to fix.first.accuracy.toDouble(), "capturedAt" to Instant.ofEpochMilli(ServerClock.toServer(fix.second)).toString())
        } catch (_: SecurityException) { null }
    }
    private fun notifySelf(call: String?, body: String, localId: String? = null, quiet: Boolean = false, shownInApp: Boolean = false) =
        notifySelfAlert(this, monitorSite, monitorUid, call, body, localId, quiet, shownInApp)
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    /** 본인이 "괜찮아"라고 답하면 20초를 다 기다리지 않고 5초 뒤부터 다시 감지한다. 센서 값과 같은 화면 스레드에서 불린다. */
    private val safeAnswer = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "safeAnswerAt") detector.answeredSafe() }

    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(safeAnswer)
        if (screenWatched) runCatching { unregisterReceiver(screenReceiver) }
        if (::sensors.isInitialized) sensors.unregisterListener(this)
        locations?.let { runCatching { LocationManagerCompat.removeUpdates(it, locationListener) } }
        wakeLock?.let { if (it.isHeld) it.release() }
        prefs.edit().putBoolean("monitoring", false).apply()
        scope.cancel(); super.onDestroy()
    }
}

/** 이 근무에서 아직 서버에 보내지 못한 충격 신호의 requestId. 없으면 null. 다른 로그인·현장·근무의 신호는 이 근무의 것이 아니다. */
/** 서비스가 직접 신호를 다시 보내는 간격: 5·10·20초, 그 뒤로는 30초마다. 30분 동안 */
internal object SignalRetry {
    const val WINDOW_MS = 30 * 60_000L
    private val STEPS = longArrayOf(5_000, 10_000, 20_000)
    fun delayMs(attempt: Int): Long = STEPS.getOrElse(attempt) { 30_000L }
}

/**
 * 본인 충격 감지 알림(103). 감시 서비스와 신호 다시 보내기(SignalRecoveryWorker·다시 시도)가 같이 쓴다.
 * quiet면 이미 떠 있는 알림을 소리·진동 없이 바꾼다.
 * shownInApp이면 앱이 이 상태를 화면에 띄운다(본인 확인·동료 호출·연결 실패 화면). 앱이 떠 있으면 떠 있던 배너를 걷고
 * 소리·배너 없이 목록에만 둔다. 배너가 같은 내용의 화면을 가렸다(9편 "수락한 동료가 없어요" 위 "앱에서 안전 상태를 확인해 주세요").
 */
internal fun notifySelfAlert(context: Context, site: String?, uid: String?, call: String?, body: String, localId: String?, quiet: Boolean = false, shownInApp: Boolean = false) {
    val nm = context.getSystemService(NotificationManager::class.java)
    val intent = Intent(context, MainActivity::class.java).putExtra("alert", true).putExtra("callId", call).putExtra("localAlert", localId).putExtra("siteId", site).putExtra("recipientId", uid)
    val open = PendingIntent.getActivity(context, 3, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val dial = PendingIntent.getActivity(context, 119, Intent(context, MainActivity::class.java).putExtra("dial119", true)
        .putExtra("siteId", site).putExtra("recipientId", uid).putExtra("callId", call), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val notification = NotificationCompat.Builder(context, "alerts").setSmallIcon(android.R.drawable.ic_dialog_alert)
        .setContentTitle("안전 확인이 필요해요").setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body)).setContentIntent(open)
        .addAction(0, "상태 확인", open).addAction(0, "119 전화 화면", dial).setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_ALARM)
        .setOnlyAlertOnce(quiet).setAutoCancel(true)
    if (alertsLoudly(AppVisibility.visible, shownInApp)) notification.setFullScreenIntent(open, true)
    else { runCatching { nm.cancel(103) }; notification.setSilent(true) }
    runCatching { nm.notify(103, notification.build()) }
}

/** 앱 안 15초 창에 남긴 답(okay·help_needed). 보내기 전이어도 답한 것이다. */
internal fun signalReplyOf(prefs: SharedPreferences): String? =
    prefs.getString("signalReply", null)?.let { runCatching { org.json.JSONObject(it).getString("response") }.getOrNull() }

/**
 * 신호를 보내지 못했을 때 크게 울리고 실패 화면(3-8)을 띄울지. 본인이 이미 괜찮다고 답했으면(알림 단추든 앱 안 15초 창이든) 울리지 않는다.
 * 답하지 않았거나 도움을 요청했으면 동료가 모를 수 있으니 울린다. 어느 쪽이든 다시 보내기는 계속한다.
 */
internal fun alarmOnSignalFailure(requestId: String, ackAlert: String?, reply: String?): Boolean =
    ackAlert != requestId && reply != "okay"

/**
 * 연결이 돌아와 앞 신호가 서버에 닿았을 때 본인 알림(103)에 쓸 문구(5편). "아직 보내지 못했어요"를 남겨 두지 않는다.
 * 지금 알림의 신호가 아니거나, 이미 "괜찮아요"라고 답했거나, 사건이 이미 끝났으면 null(알림을 다시 띄우지 않는다).
 */
internal fun recoveredSignalNotice(requestId: String, localAlert: String?, ackAlert: String?, status: String?): String? = when {
    localAlert != requestId || ackAlert == requestId || status == "closed" -> null
    status == "awaiting_worker" -> "앱에서 안전 상태를 확인해 주세요."
    else -> PEER_CALL_STARTED
}

internal fun pendingSignalFor(prefs: SharedPreferences, session: String?, site: String): String? {
    val saved = prefs.getString("pendingSignal", null) ?: return null
    if (prefs.getString("signalSession", null) != session || prefs.getString("signalSite", null) != site ||
        prefs.getString("signalAttendance", null) != prefs.getString("attendanceId", null)) return null
    return runCatching { org.json.JSONObject(saved).optString("requestId") }.getOrDefault("")
}

/** 위치를 받을 곳. 기기가 고른 위치(fused)를 먼저, 없으면 기지국·Wi-Fi, 그다음 GPS. */
internal fun locationProviders(sdk: Int): List<String> =
    listOfNotNull(if (sdk >= 31) LocationManager.FUSED_PROVIDER else null, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)

/** 2분 안에 받은 위치 가운데 가장 새 것. 오래된 위치는 사건 위치로 쓰지 않는다. */
internal fun freshestFix(fixes: List<Location>, nowNanos: Long, maxAgeNanos: Long = 120_000_000_000L): Location? =
    fixes.filter { nowNanos - it.elapsedRealtimeNanos in 0..maxAgeNanos }.maxByOrNull { it.elapsedRealtimeNanos }

/** 감시 중 알림 제목. 체험 모드는 항상 표시한다(6편). */
fun monitoringTitle(preview: Boolean) = if (preview) "체험 모드 · 움직임 감시 중" else "안전고리 · 움직임 감시 중"

/** 서버가 동료 호출을 시작했을 때. 아무도 수락하지 않았거나 알림이 가지 않았을 수 있으므로 "현장 확인 중"이라고 쓰지 않는다(5편). */
const val PEER_CALL_STARTED = "동료 호출이 시작됐어요. 앱에서 진행 상황을 확인해 주세요."
