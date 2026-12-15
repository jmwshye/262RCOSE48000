package com.safeloop.app

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * 체험 모드의 '가는 중' 60초 대본. 가상 현장(부지, 101동·102동)과 가상 동료 위치·높이를 쓰고, 내 위치는 대본대로 움직인다.
 * GPS·기압계·서버를 쓰지 않는다. 화면에는 "체험 · 가상 위치"가 늘 보인다. 실제 현장 정확도를 보여 주는 것이 아니다.
 *
 * 0~20초 부지 밖에서 걸어온다 · 20~25초 위치 오차가 커져 방향 안내를 숨긴다 · 25~32초 101동에 들어간다
 * 32~55초 계단으로 약 9m 올라간다 · 55초 뒤 동료 폰 근처에 닿는다.
 */
object EnRouteDemo {
    const val LENGTH_MS = 60_000L
    private val origin = GeoPoint(37.54460, 127.05570)
    private const val EARTH_M = 6_371_000.0

    fun geo(e: Double, n: Double) = GeoPoint(
        origin.lat + Math.toDegrees(n / EARTH_M),
        origin.lng + Math.toDegrees(e / (EARTH_M * cos(Math.toRadians(origin.lat)))),
    )

    private fun rect(e0: Double, n0: Double, e1: Double, n1: Double) = listOf(geo(e0, n0), geo(e1, n0), geo(e1, n1), geo(e0, n1))

    val plan = SitePlan(
        boundary = rect(-75.0, -55.0, 75.0, 50.0),
        zones = listOf(
            PlanZone("demo-101", "101동", rect(10.0, 0.0, 52.0, 30.0), floorsAbove = 5, floorsBelow = 1, floorHeightM = 3.0),
            PlanZone("demo-102", "102동", rect(-58.0, 6.0, -22.0, 36.0), floorsAbove = 4, floorHeightM = 3.2),
        ),
    )
    val target = geo(36.0, 18.0)
    const val TARGET_ACCURACY_M = 8.0
    /** 동료 폰은 출근한 곳보다 약 9m 위(4층 근처)에 있다고 둔다. */
    val targetHeight = TargetHeight("ok", 9.0, 2.0)

    data class Frame(val at: Long, val pos: GeoPoint, val accuracyM: Double, val headingDeg: Float?, val climbM: Double, val scene: Int)

    private val walk = listOf(
        0L to (-62.0 to -45.0), 9_000L to (-30.0 to -38.0), 20_000L to (2.0 to -12.0),
        25_000L to (6.0 to -4.0), 32_000L to (22.0 to 8.0), 55_000L to (32.0 to 15.0), 60_000L to (34.0 to 17.0),
    )

    /** 장면 시작 시각. "다음 장면" 버튼이 이 순서로 건너뛴다. */
    val scenes = listOf(0L, 20_000L, 25_000L, 32_000L, 55_000L)

    fun at(tMs: Long): Frame {
        val t = tMs.coerceIn(0, LENGTH_MS)
        val i = walk.indexOfLast { it.first <= t }.coerceAtMost(walk.size - 2)
        val (t0, p0) = walk[i]; val (t1, p1) = walk[i + 1]
        val k = ((t - t0).toDouble() / (t1 - t0)).coerceIn(0.0, 1.0)
        val e = p0.first + (p1.first - p0.first) * k
        val n = p0.second + (p1.second - p0.second) * k
        val bad = t in 20_000L until 25_000L
        val indoor = t >= 32_000L
        // 정해진 흔들림(재생할 때마다 같다). 실내·오차 큰 구간은 더 흔들린다.
        val wobble = if (bad) 18.0 else if (indoor) 3.0 else 1.5
        val ne = e + wobble * sin(t / 1300.0); val nn = n + wobble * cos(t / 1700.0)
        val accuracy = when { bad -> 70.0; indoor -> 22.0; t >= 25_000L -> 12.0; else -> 6.0 }
        val heading = Math.toDegrees(atan2(p1.first - p0.first, p1.second - p0.second)).toFloat().let { (it + 360) % 360 }
        val climb = when { t < 32_000L -> 0.0; t < 55_000L -> 9.0 * (t - 32_000L) / 23_000.0; else -> 9.0 }
        return Frame(t, geo(ne, nn), accuracy, heading.takeUnless { indoor && t >= 55_000L }, climb, scenes.indexOfLast { it <= t })
    }

    /** 대본 장면 설명. 화면 아래 작게 보인다. */
    val sceneText = listOf("부지 밖에서 걸어와요", "위치 오차가 커서 방향 안내를 숨겨요", "101동에 들어가요", "계단으로 올라가요", "동료 폰 근처예요")
}
