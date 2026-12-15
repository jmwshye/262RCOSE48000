package com.safeloop.app

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/**
 * v1 판정: 충격 앞뒤 센서로 "어떤 충격이었을 가능성이 큰지"를 추정한다. 사고 확정이 아니라 시스템 추정이다.
 * 판정은 호출 여부를 바꾸지 않는다(애매하면 호출). 기록·화면 설명·평가에만 쓴다.
 * 2026-12-02 팀 결정: "폰만 떨어졌을 가능성"도 다른 판정과 똑같이 바로 본인 확인 → 동료 호출로 간다. 판정이 틀려 사람이 쓰러진 경우를 놓치지 않기 위해서다.
 * 기준값은 실기기 기록으로 고치기 전의 가정값이다. 고칠 때는 잠근 기록과 공개 데이터로 놓침을 먼저 확인한다.
 */
enum class FallKind(val label: String) {
    HEIGHT_DROP("높은 곳에서 떨어졌을 가능성"),
    PHONE_SEPARATED("폰만 떨어졌을 가능성"),
    ON_BODY("몸에 지닌 채 충격"),
    UNKNOWN("판단 근거 부족"),
}

data class FallFeatures(
    /** 충격 직전 중력 포함 가속도가 0.5G 아래였던 가장 긴 시간. 원시 가속도가 없으면 null */
    val freeFallMs: Long?,
    /** 충격 직전보다 뒤의 기압이 높아진 만큼의 높이(m). 양수면 아래로 이동. 기압계가 없으면 null. 사람이 아니라 폰의 높이 변화다 */
    val pressureDropM: Double?,
    /** 충격 때 근접 센서가 가까움이었는지. 센서·값이 없으면 null */
    val near: Boolean?,
    /** 충격 때 밝기(lux). 센서·값이 없으면 null */
    val lux: Double?,
    /** 충격 전 3초 안에 화면이 켜져 있었는지. 값이 없으면 null */
    val screenOnBefore: Boolean?,
    /** 충격 직전 기압의 흔들림(이웃한 값 차이의 중앙값, m). 바람·문 여닫이·환기로 커진다. 모르면 null */
    val pressureNoiseM: Double? = null,
    /** 충격 직전 구간 안에서 이미 바뀌던 높이(m, 양수면 내려가던 중). 계단·승강기. 모르면 null */
    val pressureMovingM: Double? = null,
    /** 충격 1초 뒤부터 판정 때까지 계속 바뀐 높이(m, 양수면 내려가는 중). 넘어진 사람은 멈추고, 승강기는 계속 움직인다. 모르면 null */
    val pressureAfterMovingM: Double? = null,
) {
    /** 주머니·조끼 속: 가까움이면서 어둡다. 밝기를 모르면 근접만 본다. */
    val inPocket: Boolean? get() = near?.let { n -> n && (lux?.let { it < FallAssessment.DARK_LUX } ?: true) }
    /** 손에 들고 쓰던 중: 화면이 켜져 있었고 주머니 속이 아니다. */
    val inHand: Boolean? get() = screenOnBefore?.let { it && inPocket != true }
    /** 자유낙하 시간으로 계산한 높이 ½gt² (m) */
    val freeFallHeightM: Double? get() = freeFallMs?.let { val t = it / 1000.0; 0.5 * 9.80665 * t * t }
}

/**
 * phoneOnly: 높이 범위가 사람이 아니라 폰의 높이 변화라는 뜻. 기압계는 폰이 있는 곳의 높이만 재므로,
 * 폰이 몸(주머니·조끼)에 있었다는 근거가 없으면 사람이 떨어졌다고 쓰지 않는다.
 */
data class FallAssessment(val kind: FallKind, val features: FallFeatures, val reasons: List<String>, val dropRangeM: ClosedFloatingPointRange<Double>?, val phoneOnly: Boolean = false) {
    /** 화면과 기록에 쓰는 한 줄. "시스템 추정"을 앞에 붙여 사람 확인과 구분한다. */
    val summary: String get() = "시스템 추정: $detail"
    /** 판정과 높이 범위. 예: "높은 곳에서 떨어졌을 가능성 · 약 2~4m 아래", "판단 근거 부족 · 폰이 약 2~4m 아래로 이동" */
    val detail: String get() = listOfNotNull(kind.label, dropRangeM?.let { r -> val m = "약 ${meters(r.start)}~${meters(r.endInclusive)}m"; if (phoneOnly) "폰이 $m 아래로 이동" else "$m 아래" }).joinToString(" · ")

    fun toJson(): JSONObject = JSONObject().put("kind", kind.name).put("reasons", JSONArray(reasons)).apply {
        features.freeFallMs?.let { put("freeFallMs", it) }
        features.pressureDropM?.let { put("pressureDropM", round(it * 10) / 10) }
        features.near?.let { put("near", it) }
        features.lux?.let { put("lux", round(it)) }
        features.screenOnBefore?.let { put("screenOnBefore", it) }
        features.pressureNoiseM?.let { put("pressureNoiseM", round(it * 10) / 10) }
        features.pressureMovingM?.let { put("pressureMovingM", round(it * 10) / 10) }
        features.pressureAfterMovingM?.let { put("pressureAfterMovingM", round(it * 10) / 10) }
        dropRangeM?.let { put("dropFromM", it.start).put("dropToM", it.endInclusive) }
        if (phoneOnly) put("phoneOnly", true)
    }

    companion object {
        /** 기압이 이만큼 이상 내려가면 높이 변화로 본다. 폰 기압계 잡음(약 0.5m)과 문 여닫이 압력 변화보다 크게 잡았다. */
        const val HEIGHT_DROP_M = 2.0
        /** 충격 직전 기압 흔들림의 이 배수보다 작은 변화는 높이로 보지 않는다. 바람이 센 고층·개구부에서 기준이 저절로 올라간다. */
        const val PRESSURE_NOISE_FACTOR = 3.0
        /** 충격 직전 약 1.75초 사이에 이만큼 이상 높이가 바뀌고 있었으면(약 0.4m/s, 승강기 등) 기압 높이를 쓰지 않는다. */
        const val PRESSURE_MOVING_M = 0.75
        /** 충격 앞뒤가 모두 이 속도(m/s) 이상으로 같은 쪽으로 움직이면 비탈(에스컬레이터·느린 승강기)로 본다. 넘어진 뒤에는 멈추므로 뒤 속도가 0에 가깝다. */
        const val RAMP_M_PER_S = 0.2
        /** 몸에 지닌 폰이 이만큼 자유낙하하면 약 1.8m 이상 떨어진 것이다. 제자리 넘어짐은 몸이 자유낙하하지 않는다. */
        const val BODY_FREE_FALL_MS = 600L
        /** 손에서 놓친 폰은 허리 높이(약 1m)에서도 약 0.45초 자유낙하한다. 짧은 흔들림은 거른다. */
        const val HAND_FREE_FALL_MS = 250L
        /**
         * 기압 높이를 "떨어진 높이"로 쓰려면 적어도 이만큼 자유낙하가 있어야 한다.
         * 승강기·호이스트·에스컬레이터는 천천히 내려가 가속도가 0.5G 아래로 내려가지 않으므로 여기서 걸러진다(12/6 결정: 승강기 이동은 절대 추락으로 판정하지 않는다).
         */
        const val SUDDEN_FREE_FALL_MS = 250L
        /**
         * 서 있을 때(주머니·손, 약 1m)와 쓰러진 뒤(바닥 근처) 폰 높이 차이. 기압이 잰 높이에는 이만큼이 더해져 있어
         * 실제로 자유낙하한 높이는 이만큼 작다고 본다.
         */
        const val POSTURE_DROP_M = 1.0
        /**
         * 기압 높이만큼 떨어졌다면 나와야 할 자유낙하 시간(√(2h/g))의 이 비율 이상이어야 기압 높이를 쓴다. 비계·벽에 부딪히며 떨어지면
         * 자유낙하가 끊기므로 절반으로 잡았다. 짧은 승강기 운행 중 발이 걸린 정도(0.3초 안팎)는 3m 이상 높이와 맞지 않아 걸러진다. 실측 전 가정값.
         */
        const val FREE_FALL_SHARE = 0.5

        /** 기압으로 dropM 내려갔을 때 갑자기 떨어졌다고 보려면 필요한 자유낙하 시간(ms) */
        fun neededFreeFallMs(dropM: Double): Long {
            val fallM = max(0.0, dropM - POSTURE_DROP_M)
            return max(SUDDEN_FREE_FALL_MS, (FREE_FALL_SHARE * kotlin.math.sqrt(2 * fallM / 9.80665) * 1000).toLong())
        }
        /** 자유낙하로 보는 가속도(중력 포함). 1G가 멈춤, 0G가 완전한 자유낙하 */
        const val FREE_FALL_G = 0.5
        const val DARK_LUX = 10.0
        /** 화면을 쓰다 충격이 왔는지 보는 시간 */
        const val SCREEN_LOOKBACK_MS = 3_000L

        fun of(trace: SensorTrace, impactAt: Long, detectedAt: Long): FallAssessment =
            classify(features(trace.window(impactAt - 12_000, detectedAt), trace.proximityMaxCm, impactAt, detectedAt))

        /** samples에는 바뀔 때만 오는 채널의 직전 상태가 들어 있어야 한다(SensorTrace.window가 붙여 준다). */
        fun features(samples: List<SensorTrace.Sample>, proximityMaxCm: Double?, impactAt: Long, detectedAt: Long): FallFeatures {
            fun stateAt(channel: Char, at: Long) = samples.lastOrNull { it.channel == channel && it.at <= at }
            val near = proximityMaxCm?.let { maxCm -> stateAt(SensorTrace.PROXIMITY, impactAt)?.let { it.x < maxCm } }
            val lux = stateAt(SensorTrace.LIGHT, impactAt)?.x
            val screen = samples.filter { it.channel == SensorTrace.SCREEN }.let { events ->
                if (events.isEmpty()) null
                else (stateAt(SensorTrace.SCREEN, impactAt - SCREEN_LOOKBACK_MS)?.x == 1.0) ||
                    events.any { it.x == 1.0 && it.at in impactAt - SCREEN_LOOKBACK_MS..impactAt }
            }
            val p = pressure(samples, impactAt, detectedAt)
            return FallFeatures(freeFallMs(samples, impactAt), p?.dropM, near, lux, screen, p?.noiseM, p?.movingM, p?.afterMovingM)
        }

        /** 충격 직전 2초 안에서, 충격 0.5초 전까지 이어진 가장 긴 저가속 구간 */
        private fun freeFallMs(samples: List<SensorTrace.Sample>, impactAt: Long): Long? {
            val raw = samples.filter { it.channel == SensorTrace.RAW && it.at in impactAt - 2_000..impactAt }
            if (raw.size < 10) return null
            val limit = FREE_FALL_G * 9.80665
            var best = 0L
            var start: Long? = null
            var last = 0L
            for (s in raw) {
                val g = kotlin.math.sqrt(s.x * s.x + s.y * s.y + s.z * s.z)
                // 센서 값이 100ms 넘게 비면 구간을 끊는다. 빠진 동안을 자유낙하로 치지 않는다.
                if (start != null && s.at - last > 100) start = null
                if (g < limit) { if (start == null) start = s.at; last = s.at; if (impactAt - s.at <= 500) best = max(best, s.at - start) }
                else { start = null; last = s.at }
            }
            return best
        }

        private class Pressure(val dropM: Double, val noiseM: Double, val movingM: Double, val afterMovingM: Double?)

        /**
         * 충격 직전(5~1.5초 전)과 뒤(1초 뒤~판정)의 기압 중앙값 차이. 충격 순간의 압력 튐은 뺀다.
         * 직전 구간을 짧게 잡아, 그 전에 계단·사다리로 오르내린 높이가 섞이지 않게 한다.
         * 1hPa는 해수면 근처에서 약 8.3m다. 날씨에 따른 기압 변화는 몇 시간 단위라 몇 초 사이에는 무시한다.
         */
        private fun pressure(samples: List<SensorTrace.Sample>, impactAt: Long, detectedAt: Long): Pressure? {
            fun values(from: Long, to: Long) = samples.filter { it.channel == SensorTrace.PRESSURE && it.at in from..to }.map { it.x }.sorted()
            fun median(v: List<Double>) = v.takeIf { it.size >= 2 }?.let { it[it.size / 2] }
            val beforeValues = values(impactAt - 5_000, impactAt - 1_500)
            val before = median(beforeValues) ?: return null
            val after = median(values(impactAt + 1_000, detectedAt)) ?: return null
            // 흔들림은 이웃한 값끼리의 차이로 잰다. 천천히 오르내린 높이(추세)는 흔들림으로 치지 않는다.
            val ordered = samples.filter { it.channel == SensorTrace.PRESSURE && it.at in impactAt - 5_000..impactAt - 1_500 }.map { it.x }
            val noise = ordered.zipWithNext { x, y -> abs(y - x) }.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] } * 8.3
            val early = median(values(impactAt - 5_000, impactAt - 3_250)) ?: before
            val late = median(values(impactAt - 3_250, impactAt - 1_500)) ?: before
            val drop = (after - before) * 8.3
            // 충격 뒤 구간을 반으로 나눠 앞뒤를 비교한다. 넘어진 사람은 멈춰 있고, 승강기는 계속 오르내린다.
            fun center(v: List<Double>) = v.takeIf { it.isNotEmpty() }?.let { it[it.size / 2] }
            val mid = impactAt + 1_000 + (detectedAt - impactAt - 1_000) / 2
            val afterMoving = center(values(impactAt + 1_000, mid))?.let { a -> center(values(mid + 1, detectedAt))?.let { b -> (b - a) * 8.3 } }
            return if (drop.isFinite() && noise.isFinite()) Pressure(drop, noise, (late - early) * 8.3, afterMoving?.takeIf { it.isFinite() }) else null
        }

        fun classify(f: FallFeatures): FallAssessment {
            val reasons = mutableListOf<String>()
            when (f.inPocket) { true -> reasons += "주머니·조끼 속(가까움·어두움)"; false -> reasons += "주머니 밖"; null -> {} }
            if (f.screenOnBefore == true) reasons += "충격 직전 화면 켜짐"
            f.freeFallMs?.takeIf { it >= 150 }?.let { reasons += "자유낙하 %.2f초(약 %.1fm)".format(java.util.Locale.ROOT, it / 1000.0, f.freeFallHeightM) }
            f.pressureDropM?.takeIf { it >= 0.5 }?.let { reasons += "기압 %.1fm 아래".format(java.util.Locale.ROOT, it) }
            // 기압 높이를 믿을 수 있는지: 충격 전에도 높이가 바뀌던 중이거나, 흔들림에 묻힐 만큼 작으면 쓰지 않는다.
            val movingBar = max(PRESSURE_MOVING_M, 2 * (f.pressureNoiseM ?: 0.0))
            val movingBefore = abs(f.pressureMovingM ?: 0.0) >= movingBar
            // 충격 뒤 반쪽 구간은 약 1초 간격이라, 앞 구간(1.75초에 0.75m, 약 0.43m/s)과 같은 속도 기준으로 바꾼다.
            val movingAfter = abs(f.pressureAfterMovingM ?: 0.0) >= max(PRESSURE_MOVING_M / 1.75, 2 * (f.pressureNoiseM ?: 0.0))
            // 넘어짐은 계단 모양(내려간 뒤 멈춤), 느린 승강기·에스컬레이터는 비탈 모양(앞뒤로 같은 쪽으로 계속 바뀜)이다.
            // 앞(약 1.75초 간격)과 뒤(약 1초 간격) 모두 같은 쪽으로 움직이고, 그 속도로 두 구간 사이(약 5.25초)를 가면 변화의 절반 이상이 설명되면 비탈로 본다.
            val rateBefore = (f.pressureMovingM ?: 0.0) / 1.75
            val rateAfter = (f.pressureAfterMovingM ?: 0.0) / 1.0
            val noiseM = f.pressureNoiseM ?: 0.0
            val ramp = f.pressureDropM?.let { d ->
                val sameWay = rateBefore * d > 0 && rateAfter * d > 0
                sameWay && abs(rateBefore) >= RAMP_M_PER_S && abs(rateAfter) >= RAMP_M_PER_S &&
                    abs(f.pressureMovingM ?: 0.0) >= noiseM && abs(f.pressureAfterMovingM ?: 0.0) >= noiseM &&
                    (abs(rateBefore) + abs(rateAfter)) / 2 * 5.25 >= abs(d) / 2
            } == true
            // 갑자기 떨어졌다는 근거: 충격 직전 자유낙하가 기압 높이에 맞을 만큼 길었는지. 승강기·호이스트는 가속도가 0.5G 아래로 내려가지 않는다.
            // 충격 전후에 멈춰 있던 한 층 운행이 그 사이(충격 1.5초 전~1초 뒤)에 끝나도, 자유낙하가 없거나 높이에 비해 짧으면 떨어졌다고 보지 않는다.
            val sudden = f.pressureDropM?.let { (f.freeFallMs ?: 0) >= neededFreeFallMs(it) } == true
            val moving = movingBefore || movingAfter || ramp || !sudden
            val limit = max(HEIGHT_DROP_M, PRESSURE_NOISE_FACTOR * (f.pressureNoiseM ?: 0.0))
            val candidate = f.pressureDropM?.takeIf { it >= HEIGHT_DROP_M }
            if (candidate != null && movingBefore) reasons += "충격 전에도 높이가 바뀌던 중(계단·승강기 등)이라 기압 높이는 쓰지 않음"
            else if (candidate != null && movingAfter) reasons += "충격 뒤에도 높이가 계속 바뀌는 중(승강기 등)이라 기압 높이는 쓰지 않음"
            else if (candidate != null && ramp) reasons += "충격 앞뒤로 높이가 천천히 계속 바뀌어(에스컬레이터·느린 승강기 등) 기압 높이는 쓰지 않음"
            else if (candidate != null && !sudden) reasons += if ((f.freeFallMs ?: 0) < SUDDEN_FREE_FALL_MS) "충격 직전 자유낙하가 없어(승강기·호이스트 등 천천히 내려간 이동일 수 있음) 기압 높이는 쓰지 않음"
                else "충격 직전 자유낙하가 기압 높이에 비해 짧아(승강기 안에서 발이 걸린 경우 등) 기압 높이는 쓰지 않음"
            else if (candidate != null && candidate < limit) reasons += "기압 흔들림이 커서(바람·문 등) 기압 높이는 쓰지 않음"
            val fromPressure = candidate?.takeIf { !moving && it >= limit }
            // 기압계는 폰의 높이만 잰다. 폰이 몸에 있었다는 근거(주머니·조끼 속)가 있을 때만 사람의 높이로 본다.
            val personDrop = fromPressure?.takeIf { f.inPocket == true }
            val phoneDrop = fromPressure?.takeIf { f.inPocket != true }
            if (phoneDrop != null) reasons += "폰이 몸에 있었는지 몰라 기압 높이를 사람의 높이로 보지 않음"
            val bodyFall = f.inPocket == true && (f.freeFallMs ?: 0) >= BODY_FREE_FALL_MS
            val kind = when {
                personDrop != null || bodyFall -> FallKind.HEIGHT_DROP
                // 손에 든 채 크게 내려갔으면 폰만 떨어졌는지 사람이 함께 떨어졌는지 가를 수 없다.
                phoneDrop != null -> FallKind.UNKNOWN
                f.inHand == true && (f.freeFallMs ?: 0) >= HAND_FREE_FALL_MS -> FallKind.PHONE_SEPARATED
                f.inPocket == true -> FallKind.ON_BODY
                else -> FallKind.UNKNOWN
            }
            // 높이는 한 값이 아니라 범위로만 보인다. 기압이 있으면 기압을, 없으면 몸에 지닌 폰의 자유낙하를 쓴다.
            val person = personDrop ?: f.freeFallHeightM?.takeIf { bodyFall }
            val center = person ?: phoneDrop
            val range = center?.let { val spread = max(1.0, it * 0.3); halfMeter(max(0.0, it - spread))..halfMeter(it + spread) }
            return FallAssessment(kind, f, reasons, range, phoneOnly = person == null && phoneDrop != null)
        }

        fun fromJson(json: JSONObject): FallAssessment? = runCatching {
            val kind = FallKind.valueOf(json.getString("kind"))
            val reasons = json.optJSONArray("reasons")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
            fun d(key: String) = if (json.has(key)) json.getDouble(key) else null
            val features = FallFeatures(if (json.has("freeFallMs")) json.getLong("freeFallMs") else null, d("pressureDropM"),
                if (json.has("near")) json.getBoolean("near") else null, d("lux"), if (json.has("screenOnBefore")) json.getBoolean("screenOnBefore") else null,
                d("pressureNoiseM"), d("pressureMovingM"), d("pressureAfterMovingM"))
            val from = d("dropFromM"); val to = d("dropToM")
            FallAssessment(kind, features, reasons, if (from != null && to != null) from..to else null, json.optBoolean("phoneOnly", false))
        }.getOrNull()

        private fun halfMeter(value: Double) = round(value * 2) / 2
        private fun meters(value: Double) = if (value % 1.0 == 0.0) value.toInt().toString() else "%.1f".format(java.util.Locale.ROOT, value)
    }
}
