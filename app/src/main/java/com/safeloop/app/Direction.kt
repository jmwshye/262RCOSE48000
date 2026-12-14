package com.safeloop.app

import kotlin.math.*

/** 3-5 방향 화면의 계산. 안드로이드 코드가 없어 단위 테스트에서 그대로 쓴다. 각도는 북쪽 0°, 시계 방향. */
object Direction {
    /** 내가 보는 방향 부채꼴의 폭 */
    const val CONE_DEG = 60f
    private const val EARTH_M = 6_371_000.0
    private const val MAX_DISTANCE_ACCURACY_M = 100f
    private const val MAX_DIRECTION_ACCURACY_M = 60f
    private const val MAX_DIRECTION_ACCURACY_RATIO = 0.6f

    /** -180~180. 양수면 오른쪽 */
    fun relative(bearingToTarget: Float, heading: Float): Float = (((bearingToTarget - heading) % 360 + 540) % 360) - 180

    /** 부채꼴 안에 있으면 앞쪽 */
    fun ahead(relative: Float) = abs(relative) <= CONE_DEG / 2

    /** 걷는 사람이 바로 알아듣게 짧게 말한다. 길 안내가 아니라 방향만 */
    fun turnText(relative: Float): String {
        val a = abs(relative).roundToInt()
        return when {
            ahead(relative) -> "앞쪽이에요"
            a >= 150 -> "뒤쪽이에요"
            relative > 0 -> "오른쪽으로 약 ${roundTo(a, 10)}°"
            else -> "왼쪽으로 약 ${roundTo(a, 10)}°"
        }
    }

    /** 표시 조건을 통과한 거리의 반올림 문구. */
    fun distanceText(meters: Float): String = when {
        meters < 100 -> "약 ${roundTo(meters.roundToInt(), 5).coerceAtLeast(5)}m"
        meters < 1000 -> "약 ${roundTo(meters.roundToInt(), 10)}m"
        else -> "약 ${lengthText(meters)}"
    }

    /** 1km부터는 km로 쓴다. 위치가 크게 틀렸을 때 "8898530m"처럼 읽기 힘든 숫자가 나오지 않게 한다. */
    fun lengthText(meters: Float): String = when {
        meters < 1000 -> "${meters.roundToInt()}m"
        meters < 10_000 -> "%.1fkm".format(java.util.Locale.ROOT, meters / 1000)
        else -> "%,dkm".format(java.util.Locale.ROOT, (meters / 1000).roundToInt())
    }

    /**
     * 부지 그림 격자 한 칸(m). 한 칸이 minStepM보다 짧지 않은 5·10·20·50·100·200m, 그 뒤로는 500·1000·2000m…
     * 위치가 크게 틀려 틀이 수천 km가 돼도 칸이 화면에서 1px보다 작아지지 않는다(작아지면 선 수만 개를 매 프레임 그려 화면이 멈춘다).
     */
    fun gridStepM(minStepM: Float): Float {
        if (!minStepM.isFinite() || minStepM <= 5f) return 5f
        var unit = 1f
        while (true) {
            for (k in floatArrayOf(1f, 2f, 5f)) { val step = k * unit; if (step >= 5f && step >= minStepM) return step }
            unit *= 10f
        }
    }

    fun combinedAccuracy(myAccuracy: Float?, targetAccuracy: Float?): Float? {
        if (myAccuracy == null || !myAccuracy.isFinite() || myAccuracy < 0f) return null
        if (targetAccuracy == null || !targetAccuracy.isFinite() || targetAccuracy < 0f) return null
        return myAccuracy + targetAccuracy
    }

    fun distanceReliable(meters: Float, accuracyMeters: Float?): Boolean =
        meters.isFinite() && meters > 0f && accuracyMeters != null &&
            accuracyMeters in 0f..MAX_DISTANCE_ACCURACY_M

    /** 위치 오차 범위 안으로 들어오면 안내음을 더 키우지 않는다. */
    internal fun proximityVolume(meters: Float, accuracyMeters: Float): Float {
        val nearMeters = 5f
        val farMeters = 75f
        val effectiveMeters = maxOf(meters, accuracyMeters).coerceIn(nearMeters, farMeters)
        val proximity = (farMeters - effectiveMeters) / (farMeters - nearMeters)
        return 0.12f + proximity * (0.75f - 0.12f)
    }

    fun directionReliable(meters: Float, accuracyMeters: Float?): Boolean =
        accuracyMeters != null && distanceReliable(meters, accuracyMeters) &&
            accuracyMeters <= MAX_DIRECTION_ACCURACY_M &&
            accuracyMeters <= meters * MAX_DIRECTION_ACCURACY_RATIO

    /**
     * 부지 그림의 틀. 위쪽이 북쪽이고 원점(위도·경도)에서 동쪽·북쪽 m로 위치를 잰다.
     * 틀은 한 번 정하면 고정한다. 동료(빨강)는 사고가 난 자리에, 나(파랑)는 지금 자리에 그대로 찍힌다.
     */
    data class Frame(val originLat: Double, val originLng: Double, val halfSpanM: Double) {
        /** (동쪽 m, 북쪽 m). 현장 크기(수백 m)에서는 평면으로 봐도 오차가 무시할 만하다. */
        fun local(lat: Double, lng: Double): Pair<Double, Double> =
            Math.toRadians(lng - originLng) * EARTH_M * cos(Math.toRadians(originLat)) to Math.toRadians(lat - originLat) * EARTH_M

        /** 틀 가장자리 inner 비율 안에 있는지 */
        fun holds(lat: Double, lng: Double, inner: Double = .92): Boolean {
            val (e, n) = local(lat, lng)
            return abs(e) <= halfSpanM * inner && abs(n) <= halfSpanM * inner
        }
    }

    /**
     * 점들(부지 테두리가 있으면 테두리, 없으면 동료와 나)을 모두 담는 틀. 가장자리에 여유를 둔다.
     * 부지 테두리가 없을 때만 쓰는 임시 틀이고, 테두리가 생기면 테두리로 정한다.
     */
    fun frameFor(points: List<Pair<Double, Double>>, margin: Double = .3, minHalfM: Double = 30.0): Frame {
        require(points.isNotEmpty())
        val lat0 = points.map { it.first }.average(); val lng0 = points.map { it.second }.average()
        val probe = Frame(lat0, lng0, 0.0)
        val local = points.map { probe.local(it.first, it.second) }
        val minE = local.minOf { it.first }; val maxE = local.maxOf { it.first }
        val minN = local.minOf { it.second }; val maxN = local.maxOf { it.second }
        val centerE = (minE + maxE) / 2; val centerN = (minN + maxN) / 2
        val half = max(max(maxE - minE, maxN - minN) / 2 * (1 + margin), minHalfM)
        // 가운데를 위도·경도로 되돌린다.
        val lat = lat0 + Math.toDegrees(centerN / EARTH_M)
        val lng = lng0 + Math.toDegrees(centerE / (EARTH_M * cos(Math.toRadians(lat0))))
        return Frame(lat, lng, half)
    }

    /** 체험 모드의 가상 동료 거리. 위치 오차보다 충분히 멀어야 방향이 보인다. */
    fun previewMeters(accuracyMeters: Float?): Double = max(25.0, (accuracyMeters ?: 0f) * 3.0).coerceAtMost(150.0)

    /** 체험 모드: 내 위치에서 bearing 방향으로 meters 떨어진 가상 위치 */
    fun offset(latitude: Double, longitude: Double, bearingDeg: Double, meters: Double): Pair<Double, Double> {
        val lat = Math.toRadians(latitude); val lng = Math.toRadians(longitude)
        val b = Math.toRadians(bearingDeg); val d = meters / EARTH_M
        val lat2 = asin(sin(lat) * cos(d) + cos(lat) * sin(d) * cos(b))
        val lng2 = lng + atan2(sin(b) * sin(d) * cos(lat), cos(d) - sin(lat) * sin(lat2))
        return Math.toDegrees(lat2) to Math.toDegrees(lng2)
    }

    /** 나침반 값을 부드럽게 한다. 359°→1°를 한 바퀴 도는 것으로 보지 않게 각도 차이로 섞는다. */
    fun smooth(previous: Float?, next: Float, keep: Float = 0.8f): Float {
        if (previous == null) return (next % 360 + 360) % 360
        val diff = relative(next, previous)
        return ((previous + diff * (1 - keep)) % 360 + 360) % 360
    }

    /** 나침반(자북 기준)을 지도(진북 기준)에 맞춘다. 한국은 편각이 약 -8~-9도(서편)다. */
    fun trueHeading(magnetic: Float, declination: Float): Float = ((magnetic + declination) % 360 + 360) % 360

    /** 걸을 때 GPS 진행 방향을 믿기 시작하는 속도(m/s)와, 다 믿는 속도 */
    const val COURSE_MIN_SPEED = 0.9f
    const val COURSE_FULL_SPEED = 1.8f
    /** GPS 진행 방향을 쓸 수 있는 최대 위치 오차(m) */
    const val COURSE_MAX_ACCURACY_M = 20f
    /** 나침반과 GPS 진행 방향이 이보다 크게 다르면 옆걸음·뒷걸음으로 보고 섞지 않는다 */
    const val COURSE_MAX_GAP_DEG = 75f

    /**
     * 나침반과 GPS 진행 방향을 섞는다. 공사장은 철근·철골 때문에 나침반이 쉽게 틀어지므로,
     * 걷는 중이고 위치가 정확할 때는 GPS 진행 방향 쪽으로 당긴다(최대 70%). 그렇지 않으면 나침반을 그대로 쓴다.
     */
    fun fuseCourse(compass: Float?, course: Float?, speed: Float?, accuracyM: Float?): Float? {
        if (course == null || speed == null || accuracyM == null || speed < COURSE_MIN_SPEED || accuracyM > COURSE_MAX_ACCURACY_M) return compass
        if (compass == null) return if (speed >= COURSE_FULL_SPEED) (course % 360 + 360) % 360 else null
        val gap = relative(course, compass)
        if (abs(gap) > COURSE_MAX_GAP_DEG) return compass
        val weight = 0.7f * ((speed - COURSE_MIN_SPEED) / (COURSE_FULL_SPEED - COURSE_MIN_SPEED)).coerceIn(0f, 1f)
        return ((compass + gap * weight) % 360 + 360) % 360
    }

    private fun roundTo(value: Int, step: Int) = ((value + step / 2) / step) * step
}
