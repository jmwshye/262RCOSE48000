package com.safeloop.app

import kotlin.math.sqrt

/** Estimates a fall from linear acceleration, with raw acceleration as optional evidence. */
class MotionDetector(private val enhancedRules: Boolean = false, private val rules: Rules = Rules()) {
    /**
     * 거르기 규칙의 기준값. 공개 데이터 재생 평가에서 값을 바꿔 보려고 따로 둔다. 앱은 기본값만 쓴다.
     * heldFilter: 충격이 [heldMaxG]보다 약하고, 충격 전에 떨어진 흔적(0.75G 미만)이 없고, 폰이 서지도 눕지도 않은
     * 비스듬한 자세로 끝나면 손에 든 폰을 들어 올린 것으로 보고 거른다.
     */
    data class Rules(
        val heldFilter: Boolean = true,
        val heldMaxG: Double = 3.0,
    )

    companion object {
        const val WATCH_MS = 3_000L
        const val MIN_OBSERVED_MS = 2_000L
        const val COOLDOWN_MS = 20_000L
        const val ANSWER_GAP_MS = 5_000L

        private const val G = 9.81
        private const val STILL_ACCELERATION = 1.5
        private const val MAX_SAMPLE_GAP_MS = 1_000L
        private const val LATE_START_MS = 1_500L
        private const val MIN_LATE_OBSERVED_MS = 1_000L
        private const val LOW_CANDIDATE_INTERVAL_MS = 400L
        private const val LOW_LOOKBACK_MS = 700L
        private const val LOW_MAX_GAP_MS = 100L
        private const val RAW_HISTORY_MS = 6_000L

        // 일어선 채 끝난 움직임 거르기. 충격 1.5~3초 뒤 폰의 긴 축(y)이 중력과 23도 안쪽으로 서 있으면
        // 사람이 서 있거나 폰을 귀에 댄 것으로 보고 알리지 않는다. 충격이 4G 이상이면 그대로 알린다.
        // 근거(공개 데이터 오프라인 재생, UMAFall 주머니 폰 50Hz, 현장 성능 아님): 넘어짐 뒤 |y| 최댓값 0.90,
        // 오탐 46건 중 제자리 뛰기·전화 걸기·걷기 35건이 0.92 이상.
        // 기준은 같은 데이터 전체를 보고 정했으므로 과적합일 수 있다. 다른 데이터와 실제 폰으로 다시 확인해야 한다.
        const val UPRIGHT_COS = 0.92
        const val UPRIGHT_OVERRIDE_G = 4.0
        private const val UPRIGHT_FROM_MS = 1_500L
        private const val UPRIGHT_MIN_SAMPLES = 10

        // 눕는 자세로 바뀐 약한 넘어짐. 1.2G 이상 움직임 뒤 3초 중 절반 이상 정지, 1.5~3초는 90% 이상 정지,
        // 폰 방향이 70도 넘게 바뀌고 폰이 누운 채(긴 축이 수평에서 30도 안쪽) 끝나면 알린다.
        // 근거(공개 데이터 오프라인 재생, UMAFall, 현장 성능 아님): 놓친 넘어짐 37건은 충격이 1.0~2.0G로 약했지만
        // 방향 변화 68~104도, 끝 자세 |y| 0.38 이하였다. 앉기·눕기는 정지와 방향 변화가 비슷해 오탐이 조금 는다.
        const val LYING_TURN_COS = 0.342 // cos 70도
        const val LYING_END_COS = 0.5 // 긴 축이 수평에서 30도 안쪽
        private const val LYING_LATE_STILL = 0.9
        private const val LYING_STILL = 0.5

        // 되풀이 충격 수는 판단 근거로만 남긴다. 뛰기·걷기 오탐을 거르는 규칙으로 시험했지만 오탐 시도의 값이 0~1이라
        // 하나도 거르지 못해 넣지 않았다(12/15, 공개 데이터 오프라인 재생).
        private const val REPEAT_PEAK_G = 1.5
        private const val REPEAT_FROM_MS = 500L

        // 손에 든 폰 거르기(Rules.heldFilter). 끝 자세 |y|가 이 값보다 크고 UPRIGHT_COS보다 작으면 비스듬하다.
        // 기준 3.0G는 홀수 피험자만 보고 정했고(오탐 11→7/228, 넘어짐 82/83 그대로), 짝수 피험자로 한 번 확인했다
        // (넘어짐 116/125, 오탐 3/310 그대로). 공개 데이터 오프라인 재생 결과이며 현장 성능이 아니다.
        private const val HELD_LOW_COS = 0.5
    }

    private class Window(val start: Long, initialMagnitude: Double) {
        var peak = initialMagnitude
        var earlyPeak = initialMagnitude
        var observed = 0L
        var still = 0L
        var lateObserved = 0L
        var lateStill = 0L
        /** 시작 0.5초 뒤부터 크기가 1.5G를 아래에서 위로 넘은 횟수(되풀이 충격) */
        var latePeaks = 0
        private var above = true

        fun add(at: Long, previous: Long, magnitude: Double) {
            peak = maxOf(peak, magnitude)
            val isAbove = magnitude >= REPEAT_PEAK_G * G
            if (isAbove && !above && at - start >= REPEAT_FROM_MS) latePeaks++
            above = isAbove
            if (at - start <= LOW_CANDIDATE_INTERVAL_MS) earlyPeak = maxOf(earlyPeak, magnitude)
            val dt = (at - previous).coerceAtMost(200)
            val lateDt = (at - maxOf(previous, start + LATE_START_MS)).coerceIn(0, dt)
            observed += dt
            lateObserved += lateDt
            if (magnitude < STILL_ACCELERATION) {
                still += dt
                lateStill += lateDt
            }
        }

        fun hasStillness(ratio: Double) = observed >= MIN_OBSERVED_MS && still.toDouble() / observed >= ratio
        fun passesLateCheck() = lateObserved < MIN_LATE_OBSERVED_MS || lateStill.toDouble() / lateObserved >= 0.65
    }

    private var strong: Window? = null
    private var weak: Window? = null
    private val lowCandidates = ArrayDeque<Window>()
    private var lastLowCandidateAt: Long? = null
    private val rawSamples = ArrayDeque<PostureConfirmation.Sample>()
    private var lastAt: Long? = null
    private var cooldownUntil = Long.MIN_VALUE

    var lastDetectedPeakG = 0.0
        private set
    var lastImpactAt = 0L
        private set
    var lastWindow: String? = null
        private set
    val tracking get() = strong != null || weak != null || lowCandidates.isNotEmpty()

    fun answeredSafe() {
        val last = lastAt ?: return
        cooldownUntil = minOf(cooldownUntil, last + ANSWER_GAP_MS)
    }

    fun recordRaw(at: Long, x: Double, y: Double, z: Double) {
        if (!enhancedRules || !x.isFinite() || !y.isFinite() || !z.isFinite()) return
        if (rawSamples.lastOrNull()?.let { it.atMs >= at } == true) return
        rawSamples.addLast(PostureConfirmation.Sample(at, doubleArrayOf(x, y, z)))
        while (rawSamples.first().atMs < at - RAW_HISTORY_MS || rawSamples.size > 2_000) {
            rawSamples.removeFirst()
        }
    }

    fun sample(at: Long, x: Double, y: Double, z: Double): Boolean {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return false
        val previous = lastAt
        if (previous != null && at <= previous) return false
        lastAt = at
        if (previous != null && at - previous > MAX_SAMPLE_GAP_MS) clearCandidates()
        if (at < cooldownUntil) return false

        val magnitude = sqrt(x * x + y * y + z * z)
        val impactThreshold = G * if (enhancedRules) 2.0 else 3.0
        val activeStrong = strong
        val completedStrong = if (activeStrong == null) {
            if (magnitude >= impactThreshold) strong = Window(at, magnitude)
            null
        } else {
            activeStrong.add(at, checkNotNull(previous), magnitude)
            activeStrong.takeIf { at - it.start >= WATCH_MS }?.also { strong = null }
        }

        if (!enhancedRules) {
            val completed = completedStrong ?: return false
            val reason = if (completed.hasStillness(0.7)) "stillness" else null
            return finish(completed, at, reason)
        }
        if (completedStrong != null && completedStrong.observed >= MIN_OBSERVED_MS && completedStrong.passesLateCheck()) {
            if (completedStrong.hasStillness(0.5)) return finish(completedStrong, at, "stillness")
            if (PostureConfirmation.changed(rawSamples, completedStrong.start)) return finish(completedStrong, at, "posture")
        }
        val completedWeak = observeWeak(at, previous, magnitude, activeStrong != null || strong != null)
        if (completedWeak != null && completedWeak.hasStillness(0.5) && completedWeak.passesLateCheck() &&
            PostureConfirmation.changed(rawSamples, completedWeak.start)
        ) {
            return finish(completedWeak, at, "weak_impact")
        }
        val lowAlert = observeLowCandidates(at, previous, magnitude)
        if (lowAlert != null) return finish(lowAlert.first, at, lowAlert.second)
        return completedStrong?.let { finish(it, at, null) } ?: false
    }

    private fun observeWeak(at: Long, previous: Long?, magnitude: Double, strongTracking: Boolean): Window? {
        if (strongTracking || magnitude >= 2.0 * G) {
            weak = null
            return null
        }
        val active = weak
        if (active == null) {
            if (magnitude >= 1.5 * G) weak = Window(at, magnitude)
            return null
        }
        active.add(at, checkNotNull(previous), magnitude)
        return active.takeIf { at - it.start >= WATCH_MS }?.also { weak = null }
    }

    private fun observeLowCandidates(at: Long, previous: Long?, magnitude: Double): Pair<Window, String>? {
        for (candidate in lowCandidates) candidate.add(at, checkNotNull(previous), magnitude)
        while (lowCandidates.firstOrNull()?.let { at - it.start >= WATCH_MS } == true) {
            val candidate = lowCandidates.removeFirst()
            if (candidate.earlyPeak >= 1.5 * G && candidate.hasStillness(0.35) &&
                candidate.lateObserved >= MIN_LATE_OBSERVED_MS &&
                candidate.lateStill.toDouble() / candidate.lateObserved >= 0.45 &&
                hasLowAccelerationBefore(candidate.start)
            ) return candidate to "low_acceleration"
            if (endsLying(candidate)) return candidate to "lying"
        }
        if (magnitude >= 1.2 * G && lastLowCandidateAt?.let { at - it < LOW_CANDIDATE_INTERVAL_MS } != true) {
            lowCandidates.addLast(Window(at, magnitude))
            lastLowCandidateAt = at
        }
        return null
    }

    private fun hasLowAccelerationBefore(impact: Long): Boolean {
        var start: Long? = null
        var previous = 0L
        for (sample in rawSamples) {
            if (sample.atMs < impact - LOW_LOOKBACK_MS) continue
            if (sample.atMs >= impact) break
            if (sample.axes.sumOf { it * it } >= (0.75 * G) * (0.75 * G)) {
                start = null
                continue
            }
            if (start == null || sample.atMs - previous > LOW_MAX_GAP_MS) start = sample.atMs
            previous = sample.atMs
            if (sample.atMs - start >= 60) return true
        }
        return false
    }

    private fun finish(window: Window, at: Long, reason: String?): Boolean {
        lastImpactAt = window.start
        lastWindow = "window observed=${window.observed}ms still=${window.still}ms " +
            "peak=%.1fG detected=%b".format(java.util.Locale.ROOT, window.peak / 9.80665, reason != null) +
            (if (enhancedRules) features(window) else "") +
            (reason?.let { " reason=$it" } ?: "")
        if (reason == null) return false
        val skip = when {
            endsUpright(window) -> "upright"
            rules.heldFilter && endsHeld(window) -> "held"
            else -> null
        }
        if (skip != null) {
            lastWindow = lastWindow!!.replace("detected=true", "detected=false") + " skipped=$skip"
            return false
        }
        lastDetectedPeakG = window.peak / 9.80665
        cooldownUntil = at + COOLDOWN_MS
        clearCandidates()
        return true
    }

    /** 움직임 뒤 거의 멈췄고, 폰 방향이 크게 바뀌어 누운 채 끝나면 true. */
    private fun endsLying(window: Window): Boolean {
        if (!window.hasStillness(LYING_STILL) || window.lateObserved < MIN_LATE_OBSERVED_MS ||
            window.lateStill.toDouble() / window.lateObserved < LYING_LATE_STILL
        ) return false
        val before = meanRaw(window.start - 2_500, window.start - 800) ?: return false
        val after = meanRaw(window.start + UPRIGHT_FROM_MS, Long.MAX_VALUE) ?: return false
        val turn = (0..2).sumOf { before[it] * after[it] }
        return turn <= LYING_TURN_COS && kotlin.math.abs(after[1]) <= LYING_END_COS
    }

    /** 약한 충격, 떨어진 흔적 없음, 서지도 눕지도 않은 비스듬한 끝 자세. 손에 든 폰을 들어 올린 모습이다. */
    private fun endsHeld(window: Window): Boolean {
        if (window.peak >= rules.heldMaxG * G || hasLowAccelerationBefore(window.start)) return false
        val after = meanRaw(window.start + UPRIGHT_FROM_MS, Long.MAX_VALUE) ?: return false
        val y = kotlin.math.abs(after[1])
        return y > HELD_LOW_COS && y < UPRIGHT_COS
    }

    /** 판단 근거 숫자: 회전각, 충격 전·끝 자세 |y|, 충격 전 떨어짐 흔적, 되풀이 충격 수. 좌표는 넣지 않는다. */
    private fun features(window: Window): String {
        val before = meanRaw(window.start - 2_500, window.start - 800)
        val after = meanRaw(window.start + UPRIGHT_FROM_MS, Long.MAX_VALUE)
        val turn = if (before != null && after != null) {
            Math.toDegrees(kotlin.math.acos((0..2).sumOf { before[it] * after[it] }.coerceIn(-1.0, 1.0))).toInt().toString()
        } else "-"
        fun absY(v: DoubleArray?) = v?.let { "%.2f".format(java.util.Locale.ROOT, kotlin.math.abs(it[1])) } ?: "-"
        return " turn=$turn startY=${absY(before)} endY=${absY(after)} drop=${hasLowAccelerationBefore(window.start)} latePeaks=${window.latePeaks}"
    }

    /** 구간 원시 가속도 평균의 단위 벡터. 표본이 모자라면 null. */
    private fun meanRaw(from: Long, to: Long): DoubleArray? {
        val sum = DoubleArray(3)
        var n = 0
        for (sample in rawSamples) {
            if (sample.atMs < from || sample.atMs >= to) continue
            for (i in 0..2) sum[i] += sample.axes[i]
            n++
        }
        val norm = sqrt(sum.sumOf { it * it })
        if (n < UPRIGHT_MIN_SAMPLES || norm <= 0) return null
        return DoubleArray(3) { sum[it] / norm }
    }

    /** 충격 뒤 폰이 곧게 서 있고(긴 축이 중력 방향) 충격이 아주 세지 않으면 true. 원시 가속도가 없으면 false. */
    private fun endsUpright(window: Window): Boolean {
        if (window.peak >= UPRIGHT_OVERRIDE_G * G) return false
        val after = meanRaw(window.start + UPRIGHT_FROM_MS, Long.MAX_VALUE) ?: return false
        return kotlin.math.abs(after[1]) >= UPRIGHT_COS
    }

    private fun clearCandidates() {
        strong = null
        weak = null
        lowCandidates.clear()
        lastLowCandidateAt = null
    }
}
