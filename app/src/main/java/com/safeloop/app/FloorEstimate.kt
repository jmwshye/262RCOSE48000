package com.safeloop.app

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 기압으로 높이를 범위로 추정한다. 설계와 오차 근거는 docs/설계-층-추정.md.
 *
 * 12/6 결정: 층 높이는 현장마다 다르므로 앱이 임의의 층 높이로 "몇 층"이라고 말하지 않는다.
 * 먼저 높이(m)로 보이고, 관리자가 그 동의 층 높이를 입력했을 때만 괄호 안에 예상 층을 붙인다. 예: "약 8~16m 위 (약 3~5층 위)"
 *
 * 폰 기압계는 기종마다 절대값이 수 hPa(수십 m) 어긋나고, 날씨로 시간당 0.1~1hPa씩 바뀐다. 그래서 두 가지만 쓴다.
 * - 기준값: 모두가 같은 높이에 있을 때(출근, 작업 전 모임, 점심 복귀) 이 폰이 읽은 기압. 기종 차이를 없앤다.
 * - 같은 순간의 두 폰 비교: 사고 폰과 찾아가는 폰을 같은 순간 비교하면 날씨 변화가 서로 지워진다.
 * 결과는 항상 시스템 추정이고, 범위가 너무 넓으면 높이도 층도 말하지 않는다.
 */
object FloorEstimate {
    /** 1hPa ≈ 8.3m (지상 근처) */
    const val HPA_M = HPA_METERS
    /**
     * 두 폰을 같은 순간 비교할 때의 흔들림·반응 늦음 오차(m). 처음엔 1m로 잡았으나, 공개 데이터(두 폰을 같이 들고 다닌 기록,
     * PressureDatasetEval 2장)에서 오차 95%가 1.6m, 승강기 중 1.7m였고 1m 범위는 정답을 78%만 담았다. 그래서 2m.
     */
    const val PAIR_SENSOR_M = 2.0
    /** 한 폰을 기준값과 비교할 때의 순간 오차(m). 공개 데이터에서 계단으로 오르내린 7곳이 모두 이 범위 안이었다. 관리자 웹 floorBoard.ts와 같은 값. */
    const val SINGLE_SENSOR_M = 0.5
    /** 날씨로 바뀌는 기압(시간당 약 0.3hPa)을 높이로 바꾼 값(m/시간). 기준값을 맞춘 시각이 서로 다를 때만 더한다. */
    const val WEATHER_M_PER_H = 2.5
    /** 기준값을 맞춘 뒤 기압계 자체가 흘러가는 양(m/시간) */
    const val DRIFT_M_PER_H = 0.5
    /** 높이 범위의 폭이 이보다 넓으면(m) 높이를 말하지 않는다. "약 8~20m 위"까지만 말한다. 실측 전 가정값. */
    const val MAX_SPAN_M = 12.0
    /** 괄호 안 예상 층의 범위가 이만큼(층 수)보다 넓으면 층은 붙이지 않는다. "3~5층"까지만 말한다. */
    const val MAX_SPAN_FLOORS = 2
    /**
     * 기준값을 읽을 때 폰은 주머니·손에 있어 1층 바닥보다 약 1m 위다. 기준값은 모두가 지상(1층)에 모였을 때 맞춘다고 보고,
     * 1층 바닥에서의 높이는 기준값과의 차이에 이만큼을 더한다. 실측 전 가정값.
     */
    const val BASELINE_PHONE_M = 1.0
    /**
     * 폰은 바닥 위에 놓이거나 들려 있지, 슬래브 바로 아래에 있는 일은 드물다. 그래서 어느 층 바닥 아래 이만큼(m)까지는 그 층으로 본다.
     * 1층 바닥에 떨어진 폰(0m ± 0.5m)이 "지하 1층~1층"으로 나오지 않게 한다. 실측 전 가정값.
     */
    const val SLAB_SLACK_M = 0.5

    /** 모두가 같은 높이에 있을 때 읽은 기압. at: ms */
    data class Baseline(val hpa: Double, val at: Long)

    /** 높이 추정(m). 가운데 값과 ± 오차 */
    data class Height(val centerM: Double, val errorM: Double) {
        val fromM get() = centerM - errorM
        val toM get() = centerM + errorM
    }

    private fun hours(ms: Long) = abs(ms) / 3_600_000.0

    /**
     * 사고 폰이 내 폰보다 얼마나 위에 있는지(m, 양수면 위). 두 폰의 지금 기압은 몇 초 안에 읽은 값이어야 한다.
     * 사고 폰의 지금 기압은 경보가 울리고 있는 자리의 높이다(충격 뒤 중앙값). 사람이 아니라 폰의 높이다.
     * 같은 순간 비교라 기준값 이후의 날씨 변화는 지워진다. 기준값을 맞춘 시각이 다르면 그 사이 날씨 변화만큼 오차를 더한다.
     */
    fun aboveMe(target: Baseline, targetNowHpa: Double, me: Baseline, meNowHpa: Double, now: Long): Height? {
        if (listOf(target.hpa, targetNowHpa, me.hpa, meNowHpa).any { !it.isFinite() || it < 300 || it > 1100 }) return null
        val center = ((meNowHpa - targetNowHpa) - (me.hpa - target.hpa)) * HPA_M
        val error = PAIR_SENSOR_M + WEATHER_M_PER_H * hours(target.at - me.at) +
            DRIFT_M_PER_H * (hours(now - target.at) + hours(now - me.at))
        return Height(center, error)
    }

    /**
     * 1층 바닥에서 폰이 얼마나 위에 있는지(m). 기준값은 지상(1층)에서 폰을 들고 있을 때 읽었다고 보고 BASELINE_PHONE_M을 더한다.
     * 기준값을 다른 층에서 맞췄다면 그 층 바닥 높이를 baseFloorM으로 준다. 날씨 변화가 지워지지 않으므로
     * 기준값을 맞춘 뒤 시간이 지날수록 오차가 커진다. 관리자 현황판처럼 비교할 폰이 없을 때만 쓴다.
     */
    fun aboveBaseline(base: Baseline, nowHpa: Double, now: Long, baseFloorM: Double = 0.0): Height? {
        if (!base.hpa.isFinite() || !nowHpa.isFinite() || nowHpa < 300 || nowHpa > 1100) return null
        val h = hours(now - base.at)
        return Height((base.hpa - nowHpa) * HPA_M + BASELINE_PHONE_M + baseFloorM, SINGLE_SENSOR_M + (WEATHER_M_PER_H + DRIFT_M_PER_H) * h)
    }

    /** 높이 범위를 바깥쪽으로 1m 단위로 맞춘다. 폭이 너무 넓으면 null */
    private fun meters(h: Height): IntRange? {
        if (h.toM - h.fromM > MAX_SPAN_M) return null
        // 기압을 높이로 바꿀 때 생기는 소수 끝자리(7.9999m) 때문에 한 칸 넓어지지 않게 1cm 단위로 먼저 맞춘다.
        fun cm(m: Double) = Math.round(m * 100) / 100.0
        return floor(cm(h.fromM)).toInt()..ceil(cm(h.toM)).toInt()
    }

    /** 위·아래에 걸친 범위는 감추지 않고 그대로 쓴다. 예: "약 8~16m 위", "약 2~6m 아래", "약 1m 아래~7m 위" */
    private fun upDown(r: IntRange): String = when {
        r.first >= 0 -> "약 ${span(r.first, r.last)}m 위"
        r.last <= 0 -> "약 ${span(-r.last, -r.first)}m 아래"
        else -> "약 ${-r.first}m 아래~${r.last}m 위"
    }

    /** 내 폰과의 높이 차이. 범위가 넓으면 null(화면은 "높이는 알 수 없어요"). 예: "약 8~16m 위", "약 1m 아래~3m 위" */
    fun heightDiffLabel(h: Height): String? = meters(h)?.let(::upDown)

    /** 1층 바닥에서의 높이(aboveBaseline 결과). 예: "1층 바닥에서 약 5~10m 위". 범위가 넓으면 null */
    fun heightLabel(h: Height): String? = meters(h)?.let { "1층 바닥에서 ${upDown(it)}" }

    /**
     * 층 번호 범위(aboveBaseline 결과, 1층 바닥 = 0m). 0 아래는 지하(-1 = 지하 1층). 범위가 넓으면 null.
     * 그 동의 층 수를 알면 floorsAbove·floorsBelow 밖의 층은 잘라 낸다(지하가 없는 동에 "지하 1층"을 말하지 않는다).
     */
    fun floors(h: Height, floorM: Double, floorsAbove: Int? = null, floorsBelow: Int? = null): IntRange? {
        if (!(floorM > 0)) return null
        fun floorOf(m: Double): Int { val i = floor((m + SLAB_SLACK_M) / floorM).toInt(); return if (i >= 0) i + 1 else i }
        var from = floorOf(h.fromM)
        var to = floorOf(h.toM)
        if (floorsAbove != null && floorsAbove > 0) to = minOf(to, floorsAbove)
        if (floorsBelow != null) from = maxOf(from, if (floorsBelow > 0) -floorsBelow else 1)
        if (from > to) return null
        val span = to - from - (if (from < 0 && to > 0) 1 else 0)
        return (from..to).takeIf { span <= MAX_SPAN_FLOORS }
    }

    /** 층 차이 범위(양수면 위). 범위가 넓으면 null */
    fun floorDiff(h: Height, floorM: Double): IntRange? {
        if (!(floorM > 0)) return null
        val r = (h.fromM / floorM).roundToInt()..(h.toM / floorM).roundToInt()
        return r.takeIf { r.last - r.first <= MAX_SPAN_FLOORS }
    }

    /** 예: "3~4층", "지하 1층~1층", "5층". 범위가 넓으면 null */
    fun floorLabel(h: Height, floorM: Double): String? = floors(h, floorM)?.let { r ->
        val one = { f: Int -> com.safeloop.app.floorLabel(f) }
        if (r.first == r.last) one(r.first) else "${one(r.first)}~${one(r.last)}".replace(Regex("^(\\d+)층~"), "$1~")
    }

    /** 예: "약 3~4층 위", "약 1층 아래", "같은 층 근처", "같은 층이거나 1층 위", "같은 층이거나 위아래 1층". 범위가 넓으면 null */
    fun floorDiffLabel(h: Height, floorM: Double): String? = floorDiff(h, floorM)?.let { r ->
        when {
            r.first >= 1 -> "약 ${span(r.first, r.last)}층 위"
            r.last <= -1 -> "약 ${span(-r.last, -r.first)}층 아래"
            r.first == 0 && r.last == 0 -> "같은 층 근처"
            r.first == 0 -> "같은 층이거나 ${span(1, r.last)}층 위"
            r.last == 0 -> "같은 층이거나 ${span(1, -r.first)}층 아래"
            else -> "같은 층이거나 위아래 ${span(1, max(-r.first, r.last))}층"
        }
    }

    /**
     * 찾아가는 동료에게 보이는 한 줄(3-4, 3-5). 높이가 먼저이고, 관리자가 그 동의 층 높이(floorM)를 입력했을 때만 괄호로 층을 붙인다.
     * 층 높이가 없거나 층 범위가 넓으면 높이만. 높이 범위도 넓으면 null.
     * 예: "약 8~16m 위", "약 8~16m 위 (약 3~5층 위)"
     */
    fun diffLabel(h: Height, floorM: Double? = null): String? = heightDiffLabel(h)?.let { m ->
        floorM?.let { floorDiffLabel(h, it) }?.let { "$m ($it)" } ?: m
    }

    /** 관리자 현황판·기록용 한 줄(aboveBaseline 결과). 예: "1층 바닥에서 약 5~10m 위", "1층 바닥에서 약 5~10m 위 (약 3~4층)" */
    fun label(h: Height, floorM: Double? = null): String? = heightLabel(h)?.let { m ->
        floorM?.let { floorLabel(h, it) }?.let { "$m (약 $it)" } ?: m
    }

    private fun span(a: Int, b: Int) = if (a == b) "$a" else "$a~$b"
}
