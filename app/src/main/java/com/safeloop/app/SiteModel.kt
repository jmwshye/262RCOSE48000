package com.safeloop.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// 7-x 현장 지도. 사진마다 남긴 방향·기압·위치로 촬영 지점을 배치한다.
// 폰 안에서는 지점과 덮은 범위만 추정한다. 사진으로 입체 모델을 만드는 일은 서버의 외부 서비스가 맡는다.

/** 한 장의 현장 사진과 찍을 때의 센서 값. 값이 없으면 null로 두고 추정에서 뺀다. */
data class SiteShot(
    val id: String, val path: String, val time: Long, val floor: Int, val zone: String,
    val heading: Float? = null, val pitch: Float? = null, val pressure: Float? = null,
    val latitude: Double? = null, val longitude: Double? = null, val accuracy: Float? = null,
)

/** 촬영 지점의 추정 위치. 미터 단위, 첫 GPS 사진이나 구역 배치를 기준으로 한다. */
data class SiteStation(val shot: SiteShot, val x: Double, val y: Double, val z: Double)

/** 지금 있는 곳의 추정. 확정이 아니므로 화면과 기록에 항상 `추정`을 붙인다. */
data class LocationGuess(val floor: Int?, val zone: String?, val confidence: String, val basis: String) {
    fun label(): String = listOfNotNull(floor?.let(::floorLabel), zone).joinToString(" ").let { if (it.isBlank()) "" else "$it · 추정" }
}

const val FLOOR_METERS = 3.5
/** 1hPa는 지상 근처에서 약 8.3m */
const val HPA_METERS = 8.3
/** 이 차이 안이면 같은 층으로 본다. 날씨로 기압이 천천히 변하므로 넓게 잡지 않는다. */
const val SAME_FLOOR_HPA = 0.25

fun floorLabel(floor: Int) = if (floor < 0) "지하 ${-floor}층" else "${floor}층"

/** 나침반 방향을 8개 구간으로 나눈다. 0은 북쪽 */
fun headingSector(heading: Float): Int = ((((heading % 360) + 360) % 360) / 45).toInt() % 8

class SiteModel(val shots: List<SiteShot>) {
    val floors: List<Int> = shots.map { it.floor }.distinct().sorted()
    val zones: List<String> = shots.map { it.zone }.filter { it.isNotBlank() }.distinct()

    /** 한 층·구역에서 찍은 방향 구간 */
    fun sectors(floor: Int, zone: String): Set<Int> =
        shots.filter { it.floor == floor && it.zone == zone }.mapNotNull { it.heading }.map(::headingSector).toSet()

    /** 층·구역마다 8방향 중 몇 방향을 덮었는지의 평균 */
    val angleCoverage: Double = shots.groupBy { it.floor to it.zone }.keys
        .map { (floor, zone) -> sectors(floor, zone).size / 8.0 }.ifEmpty { listOf(0.0) }.average()

    /**
     * 모델 완성도 0~100. 사진 수, 방향의 다양함, 층·구역의 넓이로 계산하며 사진을 더하면 내려가지 않는다.
     * 입체 모델의 정확도가 아니라 입력이 얼마나 모였는지를 뜻한다.
     */
    val detail: Int = if (shots.isEmpty()) 0 else {
        val amount = 1 - exp(-shots.size / 12.0)
        val spread = min(1.0, (zones.size.coerceAtLeast(1) * floors.size) / 6.0)
        (100 * amount * (0.45 + 0.35 * angleCoverage + 0.20 * spread)).roundToInt().coerceIn(1, 100)
    }

    val stations: List<SiteStation> = run {
        val anchor = shots.firstOrNull { it.latitude != null && it.longitude != null }
        val base = floors.firstOrNull() ?: 0
        val zoneIndex = zones.withIndex().associate { (i, z) -> z to i }
        val perZone = mutableMapOf<String, Int>()
        shots.map { shot ->
            val z = (shot.floor - base) * FLOOR_METERS
            if (anchor != null && shot.latitude != null && shot.longitude != null) {
                val x = (shot.longitude - anchor.longitude!!) * cos(Math.toRadians(anchor.latitude!!)) * 111_320
                val y = (shot.latitude - anchor.latitude) * 110_540
                SiteStation(shot, x, y, z)
            } else {
                // GPS가 없는 실내 사진은 구역을 원 위에 늘어놓고, 같은 구역 안에서는 찍은 방향으로 조금씩 벌린다.
                val k = zoneIndex[shot.zone] ?: 0
                val n = (perZone[shot.zone] ?: 0).also { perZone[shot.zone] = it + 1 }
                val angle = 2 * PI * k / zones.size.coerceAtLeast(1)
                val heading = Math.toRadians((shot.heading ?: 0f).toDouble())
                SiteStation(shot, 8 * cos(angle) + 1.5 * n * sin(heading), 8 * sin(angle) + 1.5 * n * cos(heading), z)
            }
        }
    }

    private fun floorPressure(floor: Int): Double? =
        shots.filter { it.floor == floor }.mapNotNull { it.pressure }.sorted().let { if (it.isEmpty()) null else it[it.size / 2].toDouble() }

    /** 기압으로 층을, GPS로 구역을 추정한다. 둘 다 없으면 추정하지 않는다. */
    fun guess(pressure: Float?, latitude: Double?, longitude: Double?, accuracy: Float?): LocationGuess {
        if (shots.isEmpty()) return LocationGuess(null, null, "없음", "현장 사진이 아직 없어요")
        var floor: Int? = null
        var floorBasis: String? = null
        if (pressure != null) {
            val candidate = floors.mapNotNull { f -> floorPressure(f)?.let { f to abs(it - pressure) } }.minByOrNull { it.second }
            if (candidate != null && candidate.second <= SAME_FLOOR_HPA) { floor = candidate.first; floorBasis = "기압" }
        }
        var zone: String? = null
        var distance: Double? = null
        if (latitude != null && longitude != null) {
            val near = stations.filter { it.shot.latitude != null && it.shot.longitude != null && (floor == null || it.shot.floor == floor) }
                .map { it to metersBetween(latitude, longitude, it.shot.latitude!!, it.shot.longitude!!) }.minByOrNull { it.second }
            val limit = maxOf(30.0, (accuracy ?: 0f).toDouble())
            if (near != null && near.second <= limit) { zone = near.first.shot.zone; distance = near.second; if (floor == null) floor = near.first.shot.floor }
        }
        if (zone == null && floor != null) zone = shots.filter { it.floor == floor }.groupingBy { it.zone }.eachCount().maxByOrNull { it.value }?.key
        if (floor == null && zone == null) return LocationGuess(null, null, "없음", "기압이나 위치를 아직 못 읽었어요")
        val confidence = when { floorBasis != null && distance != null -> "보통"; distance != null && distance <= 10 -> "보통"; else -> "낮음" }
        val basis = listOfNotNull(floorBasis?.let { "층은 기압으로" }, distance?.let { "구역은 ${it.roundToInt()}m 안 사진으로" } ?: zone?.let { "구역은 그 층에서 가장 많이 찍은 곳으로" }).joinToString(", ")
        return LocationGuess(floor, zone, confidence, basis)
    }
}

fun metersBetween(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
    val dx = (lng2 - lng1) * cos(Math.toRadians((lat1 + lat2) / 2)) * 111_320
    val dy = (lat2 - lat1) * 110_540
    return sqrt(dx * dx + dy * dy)
}

/** 3D 보기용 투영. yaw로 돌려 보고, 위에서 비스듬히 내려다본다. 결과는 미터 단위의 화면 좌표 */
fun projectPoint(x: Double, y: Double, z: Double, yawDegrees: Double, tiltDegrees: Double = 58.0): Pair<Double, Double> {
    val yaw = Math.toRadians(yawDegrees)
    val rx = x * cos(yaw) - y * sin(yaw)
    val ry = x * sin(yaw) + y * cos(yaw)
    val tilt = Math.toRadians(tiltDegrees)
    return rx to (ry * cos(tilt) + z * sin(tilt))
}
