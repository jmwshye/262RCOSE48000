package com.safeloop.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * 3-5 '가는 중' 화면의 계산. 안드로이드 코드가 없어 단위 테스트에서 그대로 쓰고, 관리자 웹으로 옮길 단위다.
 * 설계: docs/설계-가는중-내비.md "코드 방향". 위치·높이는 모두 시스템 추정이다.
 */

data class GeoPoint(val lat: Double, val lng: Double)

/** 관리자가 그린 동(건물). 층 수·층 높이는 입력한 동에만 있다. */
data class PlanZone(
    val id: String,
    val name: String,
    val polygon: List<GeoPoint>,
    val floorsAbove: Int? = null,
    val floorsBelow: Int? = null,
    val floorHeightM: Double? = null,
)

/** 부지 도면. 서버 GET /sites/:siteId/plan 의 plan 과 같은 모양이다. */
data class SitePlan(val boundary: List<GeoPoint>, val zones: List<PlanZone>) {
    val isEmpty get() = boundary.size < 3 && zones.isEmpty()
}

/** 사고 폰 높이(서버 GET /incidents/:id/height). 출근한 곳보다 몇 m 위인지. status: ok · low_accuracy · too_wide · … */
/** 사고 폰의 날것 기압(서버가 그대로 넘겨줌). 사고 때 값과 출근 때 값. 두 폰 기압을 직접 견줄 때 쓴다. */
data class PairReading(val incident: FloorEstimate.Baseline, val checkIn: FloorEstimate.Baseline?)

data class TargetHeight(val status: String, val centerM: Double?, val errorM: Double?, val pair: PairReading? = null) {
    val usable get() = (status == "ok" || status == "low_accuracy") && centerM != null && errorM != null
    val height get() = if (usable) FloorEstimate.Height(centerM!!, errorM!!) else null
}

@Suppress("UNCHECKED_CAST")
fun parseSitePlan(raw: Any?): SitePlan? {
    val map = raw as? Map<String, Any?> ?: return null
    fun points(v: Any?) = (v as? List<*>)?.mapNotNull { p ->
        val m = p as? Map<String, Any?> ?: return@mapNotNull null
        val lat = (m["latitude"] as? Number)?.toDouble() ?: return@mapNotNull null
        val lng = (m["longitude"] as? Number)?.toDouble() ?: return@mapNotNull null
        GeoPoint(lat, lng)
    }.orEmpty()
    val zones = (map["zones"] as? List<*>)?.mapNotNull { z ->
        val m = z as? Map<String, Any?> ?: return@mapNotNull null
        val polygon = points(m["polygon"]).takeIf { it.size >= 3 } ?: return@mapNotNull null
        PlanZone(
            id = m["id"]?.toString() ?: return@mapNotNull null,
            name = m["name"]?.toString().orEmpty(),
            polygon = polygon,
            floorsAbove = (m["floorsAbove"] as? Number)?.toInt(),
            floorsBelow = (m["floorsBelow"] as? Number)?.toInt(),
            floorHeightM = (m["floorHeightM"] as? Number)?.toDouble()?.takeIf { it > 0 },
        )
    }.orEmpty()
    return SitePlan(points(map["boundary"]), zones).takeUnless { it.isEmpty }
}

fun parsePair(raw: Map<String, Any?>?): PairReading? {
    fun base(m: Any?): FloorEstimate.Baseline? {
        val o = m as? Map<*, *> ?: return null
        val hpa = (o["hpa"] as? Number)?.toDouble() ?: return null
        val at = (o["at"] as? String)?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: return null
        return FloorEstimate.Baseline(hpa, at)
    }
    val incident = base(raw?.get("incident")) ?: return null
    return PairReading(incident, base(raw?.get("checkIn")))
}

fun parseTargetHeight(raw: Map<String, Any?>): TargetHeight? {
    val status = raw["status"] as? String ?: return null
    return TargetHeight(status, (raw["centerM"] as? Number)?.toDouble(), (raw["errorM"] as? Number)?.toDouble())
}

/** 평면 좌표(동쪽 m, 북쪽 m) */
data class Pt(val e: Double, val n: Double) {
    fun dist(o: Pt) = hypot(e - o.e, n - o.n)
}

object PlanGeo {
    fun local(frame: Direction.Frame, p: GeoPoint) = frame.local(p.lat, p.lng).let { Pt(it.first, it.second) }

    /** 다각형 안에 있는지(짝수-홀수 규칙). 오목 다각형도 된다. */
    fun contains(poly: List<Pt>, p: Pt): Boolean {
        var inside = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val a = poly[i]; val b = poly[j]
            if ((a.n > p.n) != (b.n > p.n) && p.e < (b.e - a.e) * (p.n - a.n) / (b.n - a.n) + a.e) inside = !inside
            j = i
        }
        return inside
    }

    /** 테두리까지의 거리(m). 안쪽이면 +, 바깥이면 − */
    fun signedDistM(poly: List<Pt>, p: Pt): Double {
        if (poly.size < 3) return Double.NEGATIVE_INFINITY
        var best = Double.MAX_VALUE
        for (i in poly.indices) best = min(best, segmentDist(p, poly[i], poly[(i + 1) % poly.size]))
        return if (contains(poly, p)) best else -best
    }

    private fun segmentDist(p: Pt, a: Pt, b: Pt): Double {
        val de = b.e - a.e; val dn = b.n - a.n
        val len2 = de * de + dn * dn
        val t = if (len2 == 0.0) 0.0 else (((p.e - a.e) * de + (p.n - a.n) * dn) / len2).coerceIn(0.0, 1.0)
        return hypot(p.e - (a.e + t * de), p.n - (a.n + t * dn))
    }

    /** 구역 글("101동 3층 · 설비")에서 동 이름을 찾는다. 긴 이름부터 맞춘다("101동"이 "1동"에 먼저 걸리지 않게). */
    fun zoneByName(plan: SitePlan, zoneText: String): PlanZone? =
        plan.zones.filter { it.name.isNotBlank() && zoneText.contains(it.name) }.maxByOrNull { it.name.length }

    /**
     * 동료가 있는 동. 호출당 한 번 정한다. 구역 글의 동 이름 → 사고 좌표를 담은 동 → 사고 위치 오차(최대 30m) 안의 가장 가까운 동 순서.
     */
    fun targetZone(plan: SitePlan, frame: Direction.Frame, zoneText: String, target: GeoPoint?, targetAccuracyM: Double?): PlanZone? {
        zoneByName(plan, zoneText)?.let { return it }
        val t = target?.let { local(frame, it) } ?: return null
        val shapes = plan.zones.map { it to it.polygon.map { p -> local(frame, p) } }
        shapes.firstOrNull { contains(it.second, t) }?.let { return it.first }
        val reach = min(targetAccuracyM ?: 0.0, 30.0)
        return shapes.map { it.first to signedDistM(it.second, t) }.filter { -it.second <= reach }.maxByOrNull { it.second }?.first
    }

    /** 도면을 담는 틀. 부지 테두리가 있으면 테두리, 없으면 동들, 그것도 없으면 null */
    fun frameFor(plan: SitePlan, extra: List<GeoPoint> = emptyList()): Direction.Frame? {
        val pts = plan.boundary.takeIf { it.size >= 3 } ?: plan.zones.flatMap { it.polygon }
        if (pts.isEmpty()) return null
        return Direction.frameFor((pts + extra).map { it.lat to it.lng }, margin = .12, minHalfM = 30.0)
    }
}

/**
 * 2초마다 오는 위치를 마커 자리로 고른다. 사람이 걸을 수 없는 속도로 튄 값은 버리고, 정확한 값일수록 더 많이 따라간다.
 * 추측 항법은 쓰지 않는다(급정지·방향 전환이 많은 보행자는 앞질렀다 되돌아오는 모습이 더 나쁘다).
 */
class MarkerTrack(private val maxSpeedMps: Double = 3.0) {
    var last: Pt? = null; private set
    private var lastAt = 0L
    private var rejected = 0

    fun push(p: Pt, accuracyM: Double, atMs: Long): Pt? {
        val prev = last
        if (prev == null) { last = p; lastAt = atMs; return p }
        val dt = max(0.0, (atMs - lastAt) / 1000.0)
        // 연속으로 세 번 버렸으면 내가 정말 옮겨 간 것으로 본다(오래 실내에 있다 나온 경우).
        if (prev.dist(p) > maxSpeedMps * dt + accuracyM && rejected < 2) { rejected++; return null }
        rejected = 0
        val alpha = (8.0 / max(accuracyM, 1.0)).coerceIn(0.25, 1.0)
        val next = Pt(prev.e + (p.e - prev.e) * alpha, prev.n + (p.n - prev.n) * alpha)
        last = next; lastAt = atMs
        return next
    }
}

/** 지나온 길. 2m 넘게 옮겼을 때만 점을 더하고 300점까지 둔다. 이 폰 메모리에만 있다(올리거나 저장하지 않는다). */
class Trail(private val stepM: Double = 2.0, private val maxPoints: Int = 300) {
    val points = ArrayList<Pt>()
    fun add(p: Pt) {
        val lastPoint = points.lastOrNull()
        if (lastPoint != null && lastPoint.dist(p) < stepM) return
        points.add(p)
        if (points.size > maxPoints) points.removeAt(0)
    }
}

/**
 * 아래 판(단면)을 펼칠지. 동 안쪽으로 2번 연속 들어오면 펼치고, 테두리에서 충분히 멀어진 채 3번 연속이면 접는다.
 * 펼친 뒤 실내에서 GPS가 끊기거나 오차가 커지는 것은 정상이라 접지 않는다.
 *
 * 실제 폰(12/12)에서 건물 안 GPS 오차는 30~60m가 흔했다. 그래서 오차 30~60m는 점 가운데가 동 안일 때만 "안"으로 센다.
 * 계단을 오르면 건물 안이 거의 확실하므로, 수락 뒤 기압으로 3m 넘게 올랐고 오차 안에서 동에 닿으면 바로 펼친다.
 */
class ZoneGate {
    var open = false; private set
    private var inCount = 0
    private var outCount = 0

    fun step(signedDistM: Double?, accuracyM: Double?, climbM: Double? = null): Boolean {
        if (!open && climbM != null && climbM >= CLIMB_OPEN_M && signedDistM != null && accuracyM != null && signedDistM >= -min(accuracyM, 100.0)) {
            open = true; outCount = 0; return open
        }
        if (signedDistM == null || accuracyM == null) return open
        if (!open) {
            if (accuracyM > 60.0) return open
            val inside = if (accuracyM <= 30.0) signedDistM >= -min(accuracyM, 10.0) else signedDistM >= 0.0
            if (inside) inCount++ else inCount = 0
            if (inCount >= 2) { open = true; outCount = 0 }
        } else {
            if (accuracyM > 30.0) return open
            if (signedDistM < -(max(accuracyM, 10.0) + 10.0)) outCount++ else outCount = 0
            if (outCount >= 3) { open = false; inCount = 0 }
        }
        return open
    }

    companion object {
        /** 수락 뒤 이만큼 오르면 건물 안으로 본다(m). 기압 잡음(약 ±1m)보다 크게 잡았다. */
        const val CLIMB_OPEN_M = 3.0
    }
}

object EnRouteHeight {
    /** 두 사람이 출근한 곳의 높이가 같다는 가정에 둔 여유(m) */
    const val SAME_CHECK_IN_M = 1.0

    /** 기상청 기준값으로 날씨 변화를 뺐을 때 남는 오차(m). 관측소 값 0.1hPa 단위와 거리 차이를 감안했다. */
    const val KMA_REF_M = 1.0
    /** 두 폰이 이보다 오래 떨어져 출근했으면 출근 때 기압으로 센서 차이를 맞추지 않는다 */
    const val PAIR_CHECK_IN_GAP_MS = 30 * 60_000L

    /**
     * 출근할 때 맞춘 내 기압 기준으로 본 내 높이(출근한 곳보다 m). 사고 폰 높이와 같은 기준이다.
     * weatherDriftHpa: 출근 뒤 기상청 관측소 기압이 바뀐 양(지금 - 출근 때). 있으면 날씨 변화를 빼서 오차가 시간에 따라 커지지 않는다.
     */
    fun mine(checkIn: FloorEstimate.Baseline?, nowHpa: Double?, now: Long, weatherDriftHpa: Double? = null): FloorEstimate.Height? {
        if (checkIn == null || nowHpa == null) return null
        val h = FloorEstimate.aboveBaseline(checkIn, nowHpa, now) ?: return null
        if (weatherDriftHpa == null || !weatherDriftHpa.isFinite()) return FloorEstimate.Height(h.centerM - FloorEstimate.BASELINE_PHONE_M, h.errorM)
        val hours = (now - checkIn.at).coerceAtLeast(0L) / 3_600_000.0
        return FloorEstimate.Height(h.centerM - FloorEstimate.BASELINE_PHONE_M + weatherDriftHpa * FloorEstimate.HPA_M,
            FloorEstimate.SINGLE_SENSOR_M + KMA_REF_M + FloorEstimate.DRIFT_M_PER_H * hours)
    }

    /**
     * 두 폰 기압을 직접 견준 높이 차이(사고 폰이 나보다 위면 +). 기상청 없이도 된다.
     * 폰마다 다른 센서 차이는 두 사람이 비슷한 때 같은 곳에서 출근하며 잰 기압으로 맞춘다(출근한 곳 높이가 같다는 가정).
     * 사고 때와 지금 사이의 날씨 변화는 모르므로 그 시간만큼 오차를 키운다.
     */
    fun direct(pair: PairReading?, myCheckIn: FloorEstimate.Baseline?, myNowHpa: Double?, now: Long): FloorEstimate.Height? {
        val sub = pair?.checkIn ?: return null
        if (myCheckIn == null || myNowHpa == null || !myNowHpa.isFinite()) return null
        val gap = kotlin.math.abs(sub.at - myCheckIn.at)
        if (gap > PAIR_CHECK_IN_GAP_MS) return null
        val center = ((myNowHpa - pair.incident.hpa) + (sub.hpa - myCheckIn.hpa)) * FloorEstimate.HPA_M
        val hours = (kotlin.math.abs(now - pair.incident.at) + gap) / 3_600_000.0
        return FloorEstimate.Height(center, 2 * FloorEstimate.SINGLE_SENSOR_M + SAME_CHECK_IN_M + FloorEstimate.WEATHER_M_PER_H * hours)
    }

    /** 여러 추정을 오차가 작은 쪽에 무게를 두어 합친다. 없으면 null */
    fun fuse(all: List<FloorEstimate.Height>): FloorEstimate.Height? {
        val ok = all.filter { it.centerM.isFinite() && it.errorM.isFinite() && it.errorM > 0 }
        if (ok.isEmpty()) return null
        if (ok.size == 1) return ok[0]
        val w = ok.map { 1.0 / (it.errorM * it.errorM) }
        return FloorEstimate.Height(ok.indices.sumOf { ok[it].centerM * w[it] } / w.sum(), 1.0 / kotlin.math.sqrt(w.sum()))
    }

    /** 사고 폰이 나보다 얼마나 위에 있는지. 양수면 위 */
    fun diff(target: FloorEstimate.Height, mine: FloorEstimate.Height): FloorEstimate.Height =
        FloorEstimate.Height(target.centerM - mine.centerM, target.errorM + mine.errorM + SAME_CHECK_IN_M)

    /** 수락한 뒤 올라온 높이(m, 양수면 위). 몇 분 사이라 날씨 변화가 거의 없다. */
    fun climb(accept: FloorEstimate.Baseline?, nowHpa: Double?): Double? {
        if (accept == null || nowHpa == null || !nowHpa.isFinite()) return null
        return (accept.hpa - nowHpa) * FloorEstimate.HPA_M
    }

    /** 큰 문구. 예: "위로 약 8~10m", "아래로 약 4~6m", "비슷한 높이예요". 범위가 넓으면 null */
    fun instruction(d: FloorEstimate.Height): String? {
        if (abs(d.centerM) <= max(d.errorM, 2.0) && d.errorM <= 3.0) return "비슷한 높이예요"
        // 범위가 위아래에 걸치고 가운데가 거의 같으면 "약 4m 아래~4m 위"보다 이쪽이 읽기 쉽다. 범위는 괄호 층·캡션으로 남긴다.
        if (d.fromM < 0 && d.toM > 0 && abs(d.centerM) <= 2.0 && d.toM - d.fromM <= FloorEstimate.MAX_SPAN_M) return "비슷한 높이예요"
        val label = FloorEstimate.heightDiffLabel(d) ?: return null
        return when {
            label.endsWith(" 위") && !label.contains("아래") -> "위로 " + label.removeSuffix(" 위")
            label.endsWith(" 아래") -> "아래로 " + label.removeSuffix(" 아래")
            else -> label
        }
    }

    /** 괄호 층. 층 높이를 입력한 동에서만 붙인다. 예: "(약 3층 위)" */
    fun floorNote(d: FloorEstimate.Height, zone: PlanZone?): String? {
        val floorM = zone?.floorHeightM ?: return null
        return FloorEstimate.floorDiffLabel(d, floorM)?.let { "($it)" }
    }

    /** 수락 뒤 올라온 양. 1m 단위 */
    fun climbText(m: Double): String {
        val r = m.roundToInt()
        return when {
            r > 0 -> "수락 뒤 약 ${r}m 올라왔어요"
            r < 0 -> "수락 뒤 약 ${-r}m 내려왔어요"
            else -> "수락한 곳과 같은 높이예요"
        }
    }
}
