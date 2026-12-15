package com.safeloop.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * 폰 기압을 몇 초 읽어 한 값으로 줄인다. 기상청 기준 높이 추정(서버 weather/, docs/설계-층-추정.md 7장)의 출근 보정과 사고 기압에 쓴다.
 *
 * 순간 값 하나가 아니라 중앙값을 쓴다. 주머니에 넣고 빼는 순간(근접 센서가 바뀐 앞뒤 1초)은 뺀다.
 * 흔들림(spread)도 같이 보내서, 서버가 너무 흔들린 값(걷던 중 등)을 버릴 수 있게 한다.
 * 이 값은 기록과 시험에만 쓴다. 호출 여부·대상을 바꾸지 않는다.
 */
object Barometer {
    /** 한 번 읽는 시간(ms) */
    const val READ_MS = 5_000L
    /** 근접 센서가 바뀐 앞뒤로 이만큼(ms)은 뺀다. 주머니에 넣고 빼는 동작 */
    const val PROXIMITY_GUARD_MS = 1_000L

    /** 중앙값, 쓴 표본 수, 흔들림(최대 − 최소), 가운데 표본의 시각(elapsedRealtime ms) */
    data class Reading(val hpa: Double, val samples: Int, val spreadHpa: Double, val at: Long) {
        /** 서버로 보낼 몸체. capturedAt은 서버 시각으로 맞춘다 */
        fun body(capturedAtMs: Long): Map<String, Any?> = mapOf(
            "hpa" to Math.round(hpa * 1000) / 1000.0, "samples" to samples,
            "spreadHpa" to Math.round(spreadHpa * 1000) / 1000.0,
            "capturedAt" to java.time.Instant.ofEpochMilli(ServerClock.toServer(capturedAtMs)).toString(),
        )
    }

    /**
     * samples: (elapsedRealtime ms, hPa). proximityChanges: 근접 값이 바뀐 시각들.
     * 범위 밖 값은 버린다. 남는 표본이 없으면 null.
     */
    fun summarize(samples: List<Pair<Long, Float>>, proximityChanges: List<Long> = emptyList()): Reading? {
        val kept = samples.filter { (at, hpa) ->
            hpa.isFinite() && hpa in 300f..1100f && proximityChanges.none { abs(it - at) <= PROXIMITY_GUARD_MS }
        }.sortedBy { it.first }
        if (kept.isEmpty()) return null
        val values = kept.map { it.second.toDouble() }.sorted()
        val n = values.size
        val median = if (n % 2 == 1) values[n / 2] else (values[n / 2 - 1] + values[n / 2]) / 2
        return Reading(median, n, values.last() - values.first(), kept[n / 2].first)
    }

    /**
     * 사고 기압: 충격 시각(impactAt, elapsedRealtime ms)부터 IMPACT_SETTLE_MS 뒤의 표본만 쓴다.
     * 충격 전(떨어지기 전 높이·떨어지는 중) 값이 섞이면 떨어진 높이만큼 흔들림이 커져 서버가 큰 추락일수록 '불안정'으로 본다.
     */
    fun afterImpact(samples: List<Pair<Long, Float>>, impactAt: Long): Reading? =
        summarize(samples.filter { it.first >= impactAt + IMPACT_SETTLE_MS })

    /** 충격 뒤 기압계가 자리 잡는 시간(ms). 센서 안쪽 거르기로 바로 새 값이 되지 않는다 */
    const val IMPACT_SETTLE_MS = 500L

    fun available(context: Context) =
        (context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.getDefaultSensor(Sensor.TYPE_PRESSURE) != null

    /** 기압계가 없으면 null. 표본이 없어도 null. 읽는 동안 기다린다(READ_MS). */
    suspend fun read(context: Context, durationMs: Long = READ_MS): Reading? {
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return null
        val pressure = sensors.getDefaultSensor(Sensor.TYPE_PRESSURE) ?: return null
        val samples = mutableListOf<Pair<Long, Float>>()
        val changes = mutableListOf<Long>()
        var lastProximity: Float? = null
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val at = SystemClock.elapsedRealtime()
                synchronized(samples) {
                    when (event.sensor.type) {
                        Sensor.TYPE_PRESSURE -> samples += at to event.values[0]
                        Sensor.TYPE_PROXIMITY -> {
                            val v = event.values[0]
                            if (lastProximity != null && lastProximity != v) changes += at
                            lastProximity = v
                        }
                    }
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        if (!sensors.registerListener(listener, pressure, SensorManager.SENSOR_DELAY_NORMAL)) return null
        sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL) }
        try { delay(durationMs) } finally { sensors.unregisterListener(listener) }
        return synchronized(samples) { summarize(samples.toList(), changes.toList()) }
    }

    /** elapsedRealtime ms를 벽시계 ms로 */
    fun wallClock(elapsedMs: Long) = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - elapsedMs)
}
