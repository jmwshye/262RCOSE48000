package com.safeloop.app

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * 기압 높이 시험 기록(개발용 빌드에서만). 시험 계획은 docs/시험-기압-높이.md.
 *
 * 감시가 켜진 동안 10초마다 몇 초 기압 중앙값을 이 폰에 남긴다. 정답(지금 몇 층·몇 m)은 사람이 바꿔 두면 다음 줄부터 붙는다.
 * 내보낼 때 서버에서 기상청 현지기압을 받아 같은 줄에 붙인다. 폰 기록 자체는 서버로 보내지 않는다.
 * 팀원이 정해진 건물에서 만든 기록이다. 현장 성능이 아니다.
 */
object PressureLog {
    const val INTERVAL_MS = 10_000L
    /** 한 줄에 쓰는 최근 구간(ms) */
    const val WINDOW_MS = 4_000L
    /** 기상청 값을 붙일 때 이보다 먼 분의 값은 붙이지 않는다 */
    const val MAX_KMA_GAP_MS = 5 * 60_000L
    private const val FILE = "pressure-log.csv"
    private const val MOVING = "moving"

    enum class Role(val label: String) { TEST("시험 폰"), REFERENCE("기준 폰(한곳에 둠)") }

    /** 지금 위치(정답). 이동 중에도 떠난 층을 기억해, 도착해서 "한 층 위"를 누르면 그 층에서 센다. 0층은 없다(1 아래는 지하 1층 = -1). */
    data class Label(val floor: Int, val floorHeightM: Double?, val moving: Boolean = false) {
        /** 정답 높이(m). 출근한 1층 바닥 기준. 층 높이를 넣지 않았거나 이동 중이면 null */
        val heightM: Double? get() {
            if (moving) return null
            val h = floorHeightM?.takeIf { it > 0 } ?: return null
            return (if (floor >= 1) floor - 1 else floor) * h
        }
        private val floorText get() = if (floor < 0) "지하 ${-floor}층" else "${floor}층"
        val text: String get() = if (moving) "이동 중(${floorText}에서 출발)" else floorText
        fun up() = copy(floor = (floor + 1).let { if (it == 0) 1 else it }, moving = false)
        fun down() = copy(floor = (floor - 1).let { if (it == 0) -1 else it }, moving = false)
        fun toggleMoving() = copy(moving = !moving)
    }

    data class Row(val at: Long, val role: Role, val event: String, val device: String, val hpa: Double, val samples: Int,
                   val spreadHpa: Double, val label: Label)

    data class Kma(val at: Long, val pa: Double?, val ta: Double?, val ws10: Double?, val valid: Boolean)
    data class Station(val stn: Int, val name: String, val distanceKm: Double?)

    private fun prefs(context: Context) = context.getSharedPreferences("safeloop", Context.MODE_PRIVATE)
    private fun file(context: Context) = File(File(context.filesDir, "pressure").apply { mkdirs() }, FILE)

    fun role(context: Context): Role? = if (!BuildConfig.DEBUG) null
        else prefs(context).getString("pressureRole", null)?.let { runCatching { Role.valueOf(it) }.getOrNull() }
    fun setRole(context: Context, role: Role?) { if (BuildConfig.DEBUG) prefs(context).edit().putString("pressureRole", role?.name).apply() }

    fun label(context: Context): Label {
        val p = prefs(context)
        // 처음에는 1층(출근한 곳). 예전 빌드는 이동 중을 0으로 남겼다.
        val floor = p.getInt("pressureFloor", 1)
        return Label(if (floor == 0) 1 else floor, p.getFloat("pressureFloorHeightM", 0f).toDouble().takeIf { it > 0 },
            moving = floor == 0 || p.getBoolean("pressureMoving", false))
    }
    fun setLabel(context: Context, label: Label) {
        prefs(context).edit().putInt("pressureFloor", label.floor).putBoolean("pressureMoving", label.moving)
            .putFloat("pressureFloorHeightM", label.floorHeightM?.toFloat() ?: 0f).apply()
    }

    /** 감시 중 10초마다, 출근 보정 때 한 번. 역할을 고르지 않았으면 남기지 않는다. */
    fun record(context: Context, event: String, reading: Barometer.Reading) {
        val role = role(context) ?: return
        append(context, Row(Barometer.wallClock(reading.at), role, event, android.os.Build.MODEL, reading.hpa, reading.samples, reading.spreadHpa, label(context)))
    }

    @Synchronized fun append(context: Context, row: Row) {
        val f = file(context)
        f.appendText(encode(row) + "\n")
    }

    @Synchronized fun rows(context: Context): List<Row> {
        val f = file(context)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull(::decode)
    }

    @Synchronized fun clear(context: Context) { file(context).delete() }

    private fun num(v: Double) = String.format(Locale.ROOT, "%.3f", v)

    fun encode(r: Row): String = listOf(r.at, r.role.name, r.event, r.device.replace(',', ' '), num(r.hpa), r.samples, num(r.spreadHpa),
        if (r.label.moving) "$MOVING:${r.label.floor}" else r.label.floor.toString(), r.label.floorHeightM?.let(::num).orEmpty()).joinToString(",")

    fun decode(line: String): Row? {
        val p = line.split(',')
        if (p.size < 9) return null
        return runCatching {
            Row(p[0].toLong(), Role.valueOf(p[1]), p[2], p[3], p[4].toDouble(), p[5].toInt(), p[6].toDouble(),
                label(p[7], p[8].toDoubleOrNull()))
        }.getOrNull()
    }

    /** 기록 칸: "3", "moving:3"(3층에서 출발), 예전 기록의 "moving" */
    private fun label(text: String, floorHeightM: Double?) = when {
        text == MOVING -> Label(1, floorHeightM, moving = true)
        text.startsWith("$MOVING:") -> Label(text.substringAfter(':').toInt(), floorHeightM, moving = true)
        else -> Label(text.toInt(), floorHeightM)
    }

    const val HEADER = "time,role,event,device,phone_hpa,samples,spread_hpa,kma_stn,kma_station_km,kma_hpa,kma_observed_at,kma_lag_s,kma_ta,kma_ws10,label_floor,label_height_m"

    private val TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    /**
     * 내보낼 CSV. 각 줄에 시각이 가장 가까운(앞뒤 5분 안) 품질 통과 기상청 값을 붙인다. 실제 사고 때는 늦게 발표된 값을 쓰므로
     * 이 CSV는 정확한 분의 값이 있을 때(나중에 다시 계산한 추정)를 본다. kma_lag_s = 폰 시각 − 기상청 시각.
     */
    fun merge(rows: List<Row>, station: Station?, readings: List<Kma>): String {
        val valid = readings.filter { it.valid && it.pa != null }.sortedBy { it.at }
        val out = StringBuilder(HEADER).append('\n')
        rows.sortedBy { it.at }.forEach { r ->
            val k = valid.minByOrNull { abs(it.at - r.at) }?.takeIf { abs(it.at - r.at) <= MAX_KMA_GAP_MS }
            // 초 단위로 자른다. 소수 자릿수가 들쭉날쭉하면 Python 3.10 이하의 fromisoformat이 읽지 못한다.
            val time = Instant.ofEpochMilli(r.at).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).atZone(koreaZone).format(TIME)
            out.append(listOf(
                time, r.role.name.lowercase(), r.event, r.device, num(r.hpa), r.samples.toString(), num(r.spreadHpa),
                if (k != null) station?.stn?.toString().orEmpty() else "",
                if (k != null) station?.distanceKm?.let { String.format(Locale.ROOT, "%.1f", it) }.orEmpty() else "",
                k?.pa?.let(::num).orEmpty(),
                k?.let { Instant.ofEpochMilli(it.at).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).atZone(koreaZone).format(TIME) }.orEmpty(),
                k?.let { Math.round((r.at - it.at) / 1000.0).toString() }.orEmpty(),
                k?.ta?.let { String.format(Locale.ROOT, "%.1f", it) }.orEmpty(),
                k?.ws10?.let { String.format(Locale.ROOT, "%.1f", it) }.orEmpty(),
                if (r.label.moving) MOVING else r.label.floor.toString(),
                r.label.heightM?.let { String.format(Locale.ROOT, "%.2f", it) }.orEmpty(),
            ).joinToString(",")).append('\n')
        }
        return out.toString()
    }

    /** 서버 응답(GET /sites/{id}/weather/pressure)을 읽는다 */
    fun parseSeries(body: Map<String, Any?>): Pair<Station?, List<Kma>> {
        val s = body["station"] as? Map<*, *>
        val station = s?.let { Station((it["stn"] as Number).toInt(), it["name"]?.toString().orEmpty(), (it["distanceKm"] as? Number)?.toDouble()) }
        val readings = (body["readings"] as? List<*>).orEmpty().mapNotNull { r ->
            val m = r as? Map<*, *> ?: return@mapNotNull null
            val at = runCatching { Instant.parse(m["observedAt"].toString()).toEpochMilli() }.getOrNull() ?: return@mapNotNull null
            Kma(at, (m["pa"] as? Number)?.toDouble(), (m["ta"] as? Number)?.toDouble(), (m["ws10"] as? Number)?.toDouble(), m["valid"] == true)
        }
        return station to readings
    }

    /** 기록 구간을 서버 조회 한도(24시간)로 나눈다 */
    fun chunks(from: Long, to: Long, maxMs: Long = 24 * 3_600_000L): List<Pair<Long, Long>> {
        if (to <= from) return listOf(from - 60_000 to from + 60_000)
        val out = mutableListOf<Pair<Long, Long>>()
        var start = from
        while (start < to) { val end = minOf(to, start + maxMs); out += start to end; start = end }
        return out
    }
}
