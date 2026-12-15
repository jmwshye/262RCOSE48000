package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

/** 만든 센서 흐름으로 v1 판정·기록 파일·재생 평가를 확인한다. 실제 넘어짐 성능을 보여 주는 시험이 아니다. */
class FallAssessmentTest {
    private val g = 9.80665

    /** 충격(0ms) 앞 10초~뒤 3.5초. 20ms 간격 가속도, 200ms 간격 기압. */
    private fun trace(
        freeFallMs: Long = 0, pressureDropM: Double? = null, near: Boolean? = null, lux: Double? = null,
        screenOnAt: Long? = null, stillAfter: Boolean = true, rawGap: LongRange? = null, pressureNoise: Double = 0.0,
    ): List<SensorTrace.Sample> {
        val out = mutableListOf<SensorTrace.Sample>()
        near?.let { out += SensorTrace.Sample(-15_000, SensorTrace.PROXIMITY, if (it) 0.0 else 5.0) }
        lux?.let { out += SensorTrace.Sample(-15_000, SensorTrace.LIGHT, it) }
        out += SensorTrace.Sample(-15_000, SensorTrace.SCREEN, 0.0)
        screenOnAt?.let { out += SensorTrace.Sample(it, SensorTrace.SCREEN, 1.0) }
        for (t in -10_000L..3_500L step 20) {
            val impact = t in 0L..20L
            val linear = when { impact -> 4.0 * g; t > 20 && !stillAfter -> if ((t / 100) % 2 == 0L) 6.0 else 0.5; else -> 0.1 }
            out += SensorTrace.Sample(t, SensorTrace.LINEAR, linear)
            if (rawGap != null && t in rawGap) continue
            val raw = when { impact -> 4.0 * g; t in -freeFallMs until 0L -> 0.3; else -> g }
            out += SensorTrace.Sample(t, SensorTrace.RAW, 0.0, 0.0, raw)
        }
        if (pressureDropM != null) for (t in -10_000L..3_500L step 200) {
            val base = 1000.0 + if (t >= 0) pressureDropM / 8.3 else 0.0
            out += SensorTrace.Sample(t, SensorTrace.PRESSURE, base + if ((t / 200) % 2 == 0L) pressureNoise else -pressureNoise)
        }
        return out.sortedBy { it.at }
    }

    private fun judge(samples: List<SensorTrace.Sample>, proximityMax: Double? = 5.0) = FallAssessment.classify(FallAssessment.features(samples, proximityMax, 0, 3_000))

    /** 기압만 바꾼 흐름. heightAt(t)는 그 시각의 폰 높이(m, 위가 양수). */
    private fun withPressure(base: List<SensorTrace.Sample>, heightAt: (Long) -> Double) =
        (base.filter { it.channel != SensorTrace.PRESSURE } + (-10_000L..3_500L step 200).map { t -> SensorTrace.Sample(t, SensorTrace.PRESSURE, 1000.0 - heightAt(t) / 8.3) }).sortedBy { it.at }

    @Test fun pressureDropInHandIsPhoneHeightNotPerson() {
        val a = judge(trace(pressureDropM = 3.0, freeFallMs = 450, near = false, lux = 300.0, screenOnAt = -1_500))
        assertEquals("손에 든 채 내려갔으면 폰만인지 사람도인지 가를 수 없다", FallKind.UNKNOWN, a.kind)
        assertTrue(a.phoneOnly)
        assertEquals("판단 근거 부족 · 폰이 약 2~4m 아래로 이동", a.detail)
    }

    @Test fun pressureDropWithoutPocketEvidenceIsNotPersonHeight() {
        val a = judge(trace(pressureDropM = 3.0, freeFallMs = 400), proximityMax = null)
        assertNotEquals(FallKind.HEIGHT_DROP, a.kind)
        assertTrue(a.phoneOnly)
    }

    @Test fun gustyPressureRaisesTheBar() {
        // 직전 기압이 ±0.15hPa(이웃 값 차이 약 2.5m) 흔들리면 기준이 약 7.5m로 올라가, 몇 m 변화는 높이로 쓰지 않는다.
        val a = judge(trace(pressureDropM = 5.0, freeFallMs = 500, pressureNoise = 0.15, near = true, lux = 1.0))
        assertEquals(FallKind.ON_BODY, a.kind)
        assertNull(a.dropRangeM)
        assertTrue(a.reasons.any { it.contains("흔들림") })
    }

    @Test fun descendingInElevatorBeforeImpactIsNotAFallFromHeight() {
        // 충격 전부터 초속 1m로 내려가던 중(승강기). 충격 뒤에는 멈춤.
        val a = judge(withPressure(trace(near = true, lux = 1.0)) { t -> if (t < 0) -t / 1000.0 else 0.0 })
        assertNotEquals(FallKind.HEIGHT_DROP, a.kind)
        assertTrue(a.reasons.any { it.contains("승강기") })
    }

    @Test fun elevatorThatKeepsMovingAfterImpactIsNotAFallFromHeight() {
        // 충격 순간 승강기가 내려가기 시작해 초속 1.5m로 계속 내려감. 충격 전에는 멈춰 있었다(공개 데이터에서 남던 경우).
        val a = judge(withPressure(trace(near = true, lux = 1.0)) { t -> if (t < 0) 0.0 else -1.5 * t / 1000.0 })
        assertTrue(a.features.pressureDropM!! >= FallAssessment.HEIGHT_DROP_M)
        assertNotEquals(FallKind.HEIGHT_DROP, a.kind)
        assertNull(a.dropRangeM)
        assertTrue(a.reasons.any { it.contains("충격 뒤에도") })
    }

    @Test fun oneFloorHoistRideAroundTheImpactIsNotAFall() {
        // 호이스트가 충격 1.5초 전에 출발해 1초 뒤에 한 층(3m) 내려와 멈춤. 앞뒤 구간은 모두 멈춰 있어 움직임으로는 못 거른다.
        // 몸에 지닌 폰이 자유낙하하지 않았으니(승강기는 0.5G 아래로 안 내려감) 떨어졌다고 보지 않는다.
        val a = judge(withPressure(trace(near = true, lux = 1.0)) { t -> when { t < -1_500 -> 3.0; t < 1_000 -> 3.0 * (1_000 - t) / 2_500.0; else -> 0.0 } })
        assertTrue(a.features.pressureDropM!! >= FallAssessment.HEIGHT_DROP_M)
        assertNotEquals(FallKind.HEIGHT_DROP, a.kind)
        assertNull(a.dropRangeM)
        assertTrue(a.reasons.any { it.contains("자유낙하가 없어") })
    }

    @Test fun stumbleDuringHoistRideIsTooShortForTheHeight() {
        // 위와 같은 한 층(3m) 운행 중 발이 걸려 0.3초 저가속. 3m 아래라면 바닥 근처 1m를 빼고도 약 0.64초 자유낙하해야 하니 그 절반(0.32초)에 못 미친다.
        val a = judge(withPressure(trace(freeFallMs = 300, near = true, lux = 1.0)) { t -> when { t < -1_500 -> 3.0; t < 1_000 -> 3.0 * (1_000 - t) / 2_500.0; else -> 0.0 } })
        assertNotEquals(FallKind.HEIGHT_DROP, a.kind)
        assertNull(a.dropRangeM)
        assertTrue(a.reasons.any { it.contains("높이에 비해 짧아") })
    }

    @Test fun neededFreeFallGrowsWithHeight() {
        assertEquals(FallAssessment.SUDDEN_FREE_FALL_MS, FallAssessment.neededFreeFallMs(2.0))
        assertEquals(319.0, FallAssessment.neededFreeFallMs(3.0).toDouble(), 2.0) // 2m 자유낙하 0.64초의 절반
        assertEquals(677.0, FallAssessment.neededFreeFallMs(10.0).toDouble(), 2.0) // 9m 자유낙하 1.35초의 절반
    }

    @Test fun realDropThenLyingStillKeepsTheHeight() {
        // 3m 떨어진 뒤 바닥에 멈춰 있음. 충격 뒤 기압이 그대로라 높이를 쓴다.
        val a = judge(withPressure(trace(freeFallMs = 400, near = true, lux = 1.0)) { t -> if (t < 0) 3.0 else 0.0 })
        assertEquals(FallKind.HEIGHT_DROP, a.kind)
        assertEquals(0.0, a.features.pressureAfterMovingM!!, 0.05)
    }

    @Test fun slowSteadyDescentIsARampNotAFall() {
        // 에스컬레이터·느린 승강기처럼 초속 0.4m로 계속 내려감. 앞뒤 구간 각각은 기준(0.75m)을 못 넘지만, 넘어짐(계단 모양)이 아니라 비탈 모양이다.
        val a = judge(withPressure(trace(near = true, lux = 1.0)) { t -> -0.4 * t / 1000.0 })
        assertTrue(a.features.pressureDropM!! >= FallAssessment.HEIGHT_DROP_M)
        assertNull(a.dropRangeM)
        assertTrue(a.reasons.any { it.contains("천천히 계속") })
    }

    @Test fun walkingDownStairsThenFallingKeepsTheHeight() {
        // 초속 0.3m로 계단을 내려가다 3m 떨어지고 멈춤. 충격 뒤에는 멈춰 있으니 비탈이 아니다. 기압 높이에 계단 몫이 더해져(약 3.5m) 자유낙하도 그만큼(0.7초).
        val a = judge(withPressure(trace(freeFallMs = 700, near = true, lux = 1.0)) { t -> if (t < 0) -0.3 * t / 1000.0 + 3.0 else 0.0 })
        assertEquals(FallKind.HEIGHT_DROP, a.kind)
    }

    @Test fun climbingEarlierDoesNotHideARealDrop() {
        // 10~6초 전에 사다리로 3m 올라간 뒤 멈춰 있다가 3m 떨어짐. 직전 구간만 기준으로 삼아 떨어진 높이를 그대로 본다.
        val a = judge(withPressure(trace(freeFallMs = 400, near = true, lux = 1.0)) { t -> when { t < -6_000 -> 0.0; t < 0 -> 3.0; else -> 0.0 } })
        assertEquals(FallKind.HEIGHT_DROP, a.kind)
        assertEquals(3.0, a.features.pressureDropM!!, 0.05)
    }


    @Test fun pressureDropInPocketIsHeightDropWithRange() {
        val a = judge(trace(pressureDropM = 3.0, freeFallMs = 400, near = true, lux = 2.0))
        assertEquals(FallKind.HEIGHT_DROP, a.kind)
        assertEquals(3.0, a.features.pressureDropM!!, 0.05)
        assertEquals(2.0, a.dropRangeM!!.start, 0.01)
        assertEquals(4.0, a.dropRangeM!!.endInclusive, 0.01)
        assertTrue(a.summary.startsWith("시스템 추정"))
    }

    @Test fun longFreeFallOnBodyWithoutBarometerIsHeightDrop() {
        val a = judge(trace(freeFallMs = 700, near = true, lux = 1.0))
        assertEquals(FallKind.HEIGHT_DROP, a.kind)
        assertEquals(680.0, a.features.freeFallMs!!.toDouble(), 20.0)
        // ½gt², t≈0.68초 → 약 2.3m. 범위로만 보인다.
        assertTrue(a.dropRangeM!!.start <= 2.3 && a.dropRangeM!!.endInclusive >= 2.3)
    }

    @Test fun dropFromHandWhileUsingScreenIsPhoneSeparated() {
        val a = judge(trace(freeFallMs = 450, near = false, lux = 300.0, screenOnAt = -1_500))
        assertEquals(FallKind.PHONE_SEPARATED, a.kind)
        assertNull("폰만 떨어진 높이는 사람의 높이가 아니다", a.dropRangeM)
    }

    @Test fun shortFreeFallInHandIsNotPhoneSeparated() {
        assertNotEquals(FallKind.PHONE_SEPARATED, judge(trace(freeFallMs = 100, near = false, lux = 300.0, screenOnAt = -1_000)).kind)
    }

    @Test fun pocketImpactWithoutFallIsOnBody() {
        val a = judge(trace(near = true, lux = 3.0, pressureDropM = 0.2))
        assertEquals(FallKind.ON_BODY, a.kind)
        assertNull(a.dropRangeM)
    }

    @Test fun brightNearReadingIsNotPocket() {
        assertEquals(false, judge(trace(near = true, lux = 500.0)).features.inPocket)
    }

    @Test fun missingSensorsGiveUnknown() {
        val a = judge(trace().filter { it.channel != SensorTrace.SCREEN }, proximityMax = null)
        assertEquals(FallKind.UNKNOWN, a.kind)
        assertNull(a.features.near)
        assertNull(a.features.screenOnBefore)
    }

    @Test fun barometerNoiseIsNotHeight() {
        val a = judge(trace(pressureDropM = 0.0, pressureNoise = 0.05, near = true, lux = 1.0))
        assertEquals(FallKind.ON_BODY, a.kind)
    }

    @Test fun screenTurnedOnLongBeforeImpactStillCountsWhileOn() {
        assertEquals(true, judge(trace(near = false, lux = 200.0, screenOnAt = -8_000)).features.screenOnBefore)
    }

    @Test fun sensorGapIsNotCountedAsFreeFall() {
        val a = judge(trace(freeFallMs = 700, near = true, lux = 1.0, rawGap = -500L..-300L))
        assertTrue("빠진 구간 뒤 짧은 저가속만 남는다", a.features.freeFallMs!! < 300)
    }

    @Test fun traceKeepsLastStateAfterOldSamplesDrop() {
        val t = SensorTrace(keepMs = 1_000)
        t.add(0, SensorTrace.PROXIMITY, 0.0)
        for (at in 100L..5_000L step 100) t.add(at, SensorTrace.LINEAR, 0.1)
        assertEquals(0.0, t.stateAt(SensorTrace.PROXIMITY, 5_000)!!.x, 0.0)
        assertEquals(SensorTrace.PROXIMITY, t.window(4_500, 5_000).first().channel)
    }

    @Test fun fileRoundTripAndReplayMatchLiveDetection() {
        val samples = trace(freeFallMs = 700, near = true, lux = 1.0)
        val text = TraceFile.encode(linkedMapOf("detected" to "true", "highRisk" to "false", "proximityMaxCm" to "5.0"), samples.map { it.copy(at = it.at + 50_000) }, 50_000)
        val decoded = TraceFile.decode(text)
        assertEquals(samples.size, decoded.samples.size)
        assertEquals(5.0, decoded.proximityMaxCm!!, 0.0)
        val result = TraceReplay.run(decoded)
        assertTrue(result.detected)
        assertEquals(FallKind.HEIGHT_DROP, result.assessment!!.kind)
    }

    @Test fun replayUsesTheSameRuleRegardlessOfRecordedHighRiskStatus() {
        val samples = (0L..3_000L step 20).map { at ->
            SensorTrace.Sample(at, SensorTrace.LINEAR, if (at == 0L) 22.0 else 0.0, 0.0, 0.0)
        }
        val normal = TraceReplay.run(TraceFile.Trace(mapOf("highRisk" to "false"), samples))
        val highRisk = TraceReplay.run(TraceFile.Trace(mapOf("highRisk" to "true"), samples))
        assertTrue(normal.detected)
        assertEquals(normal, highRisk)
    }

    @Test fun replayDoesNotCallWhenMovementContinues() {
        val text = TraceFile.encode(mapOf("detected" to "false"), trace(stillAfter = false), 0)
        assertFalse(TraceReplay.run(TraceFile.decode(text)).detected)
    }

    @Test fun summaryCountsMissesAndFalseCalls() {
        val hit = TraceReplay.Result(true, null)
        val miss = TraceReplay.Result(false, null)
        val s = TraceReplay.summarize(listOf(TraceSituation.FALL to hit, TraceSituation.FALL to miss, TraceSituation.DAILY to hit, TraceSituation.PHONE_DROP to miss, null to hit))
        assertEquals(2, s.falls); assertEquals(1, s.misses); assertEquals(2, s.others); assertEquals(1, s.othersCalled); assertEquals(1, s.unlabeled)
    }

    @Test fun rejectsOtherFiles() {
        assertThrows(IllegalArgumentException::class.java) { TraceFile.decode("t,ch,x,y,z\n0,L,1,2,3") }
    }
}
