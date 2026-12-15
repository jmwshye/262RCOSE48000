package com.safeloop.app

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 찍는 순간의 센서 값. 카메라를 열기 직전에 읽어 둔다. */
data class SitePose(val heading: Float? = null, val pitch: Float? = null, val pressure: Float? = null)

/**
 * 현장 사진과 센서 값을 이 폰에만 저장한다. 서버 전송은 관리자가 현장별로 켠 뒤에 붙인다.
 * 위치 추정 결과는 `safeloop` 설정의 siteGuess에 남겨 확인 요청의 위치 칸에 쓴다.
 */
class SiteScanStore(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("site-scan", Context.MODE_PRIVATE)
    private val safety = app.getSharedPreferences("safeloop", Context.MODE_PRIVATE)
    var shots by mutableStateOf(prepare(app))
        private set

    /** 계정·현장이 바뀌었으면 이전 사진을 지우고, 보관 기간이 지난 사진도 지운다. */
    private fun prepare(app: Application): List<SiteShot> {
        val repo = Repository(app)
        val owner = siteScanOwner(repo.currentUser?.uid, repo.siteId)
        val stored = load()
        val wipe = mustWipeSiteScans(prefs.getString("owner", null), owner)
        val kept = if (wipe) emptyList() else keptShots(stored, System.currentTimeMillis())
        (stored - kept.toSet()).forEach { deleteCapture(it.path) }
        if (wipe) safety.edit().remove("siteGuess").remove("siteGuessAt").apply()
        prefs.edit().putString("owner", owner).apply()
        if (kept.size != stored.size) save(kept)
        return kept
    }
    // 사진 목록이 바뀔 때만 모형을 다시 계산한다(화면이 다시 그려질 때마다 계산하지 않음).
    private var cached: Pair<List<SiteShot>, SiteModel>? = null
    val model: SiteModel get() { val now = shots; cached?.let { if (it.first === now) return it.second }; return SiteModel(now).also { cached = now to it } }
    var guess by mutableStateOf<LocationGuess?>(null)
        private set
    var lastFloor by mutableIntStateOf(prefs.getInt("lastFloor", 1))
        private set
    var lastZone by mutableStateOf(prefs.getString("lastZone", "").orEmpty())
        private set
    private var pending: Triple<String, SitePose, Pair<Int, String>>? = null
    private var location: android.location.Location? = null

    /** 촬영 요청마다 새 id를 만들고 그때의 센서 값을 붙여 둔다. */
    fun beginShot(floor: Int, zone: String, pose: SitePose): String {
        val id = UUID.randomUUID().toString()
        pending = Triple(id, pose, floor to zone)
        lastFloor = floor; lastZone = zone
        prefs.edit().putInt("lastFloor", floor).putString("lastZone", zone).apply()
        return id
    }
    val pendingId get() = pending?.first

    fun addShot(id: String, path: String) {
        val (pendingId, pose, where) = pending ?: return
        if (pendingId != id) return
        pending = null
        java.io.File(originalPathOf(path)).delete()
        val fix = location?.takeIf { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 120_000_000_000L }
        shots = shots + SiteShot(id, path, System.currentTimeMillis(), where.first, where.second, pose.heading, pose.pitch, pose.pressure,
            fix?.latitude, fix?.longitude, fix?.accuracy)
        save()
    }

    fun remove(id: String) {
        shots.firstOrNull { it.id == id }?.let { deleteCapture(it.path) }
        shots = shots.filter { it.id != id }
        save()
    }

    fun clear() { shots.forEach { deleteCapture(it.path) }; shots = emptyList(); save(); safety.edit().remove("siteGuess").remove("siteGuessAt").apply() }

    /** 위치 권한이 있으면 마지막으로 알려진 위치를 읽는다. 새로 요청하지는 않는다. */
    fun refreshLocation() {
        val app = getApplication<Application>()
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        location = runCatching {
            val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            manager.getProviders(true).mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.elapsedRealtimeNanos }
        }.getOrNull()
    }

    fun updateGuess(pressure: Float?) {
        val fix = location
        guess = model.guess(pressure, fix?.latitude, fix?.longitude, fix?.accuracy)
        safety.edit().putString("siteGuess", guess?.label()?.takeIf { it.isNotBlank() }).putLong("siteGuessAt", System.currentTimeMillis()).apply()
    }

    private fun save(list: List<SiteShot> = shots) {
        prefs.edit().putString("shots", JSONArray(list.map {
            JSONObject().put("id", it.id).put("path", it.path).put("time", it.time).put("floor", it.floor).put("zone", it.zone)
                .put("heading", it.heading).put("pitch", it.pitch).put("pressure", it.pressure)
                .put("lat", it.latitude).put("lng", it.longitude).put("acc", it.accuracy)
        }).toString()).apply()
    }

    private fun load(): List<SiteShot> = runCatching {
        val array = JSONArray(prefs.getString("shots", null) ?: return emptyList())
        (0 until array.length()).map { array.getJSONObject(it) }.map { j ->
            fun f(key: String) = if (j.isNull(key)) null else j.optDouble(key).takeIf { it.isFinite() }?.toFloat()
            fun d(key: String) = if (j.isNull(key)) null else j.optDouble(key).takeIf { it.isFinite() }
            SiteShot(j.getString("id"), j.getString("path"), j.getLong("time"), j.getInt("floor"), j.getString("zone"), f("heading"), f("pitch"), f("pressure"), d("lat"), d("lng"), f("acc"))
        }.filter { java.io.File(it.path).exists() }
    }.getOrDefault(emptyList())
}

/** 나침반 방향·기울기·기압을 계속 읽는다. 화면이 보일 때만 켠다. */
@Composable
fun rememberSitePose(): State<SitePose> {
    val context = LocalContext.current
    val pose = remember { mutableStateOf(SitePose()) }
    DisposableEffect(Unit) {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val rotation = FloatArray(9); val orientation = FloatArray(3)
        var lastAt = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val now = SystemClock.elapsedRealtime()
                if (event.sensor.type == Sensor.TYPE_PRESSURE) { pose.value = pose.value.copy(pressure = event.values[0]); return }
                if (now - lastAt < 250) return
                lastAt = now
                SensorManager.getRotationMatrixFromVector(rotation, event.values)
                SensorManager.getOrientation(rotation, orientation)
                val heading = ((Math.toDegrees(orientation[0].toDouble()) + 360) % 360).toFloat()
                pose.value = pose.value.copy(heading = heading, pitch = Math.toDegrees(orientation[1].toDouble()).toFloat())
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        manager.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL) }
        onDispose { manager.unregisterListener(listener) }
    }
    return pose
}
