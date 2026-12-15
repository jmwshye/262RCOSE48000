package com.safeloop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnhancedMotionDetectorTest {
    @Test fun sharedRulesAcceptTwoGWithLateStillness() {
        val detector = MotionDetector(enhancedRules = true)
        assertFalse(detector.sample(1_000, 21.0, 0.0, 0.0))
        assertEquals(4_000L, (1_020L..4_000L step 20).first { detector.sample(it, 0.0, 0.0, 0.0) })
    }

    @Test fun stillnessInFirstHalfAloneIsInsufficient() {
        val detector = MotionDetector(enhancedRules = true)
        detector.sample(1_000, 32.0, 0.0, 0.0)
        assertFalse((1_020L..4_000L step 20).any {
            detector.sample(it, if (it <= 2_500) 0.0 else 4.0, 0.0, 0.0)
        })
    }

    @Test fun sustainedTiltSupportsBothStrongAndWeakImpacts() {
        fun reason(impact: Double, movingUntil: Long): String? {
            val detector = MotionDetector(enhancedRules = true)
            val alerts = (0L..4_000L step 20).filter { time ->
                if (time < 1_000) detector.recordRaw(time, 0.0, 0.0, 9.81)
                else detector.recordRaw(time, 9.81, 0.0, 0.0)
                val magnitude = when {
                    time == 1_000L -> impact
                    time in 1_020L..movingUntil -> 4.0
                    else -> 0.0
                }
                detector.sample(time, magnitude, 0.0, 0.0)
            }
            assertEquals(listOf(4_000L), alerts)
            return detector.lastWindow?.substringAfter("reason=")
        }
        assertEquals("posture", reason(21.0, 2_740))
        assertEquals("weak_impact", reason(16.0, 1_000))
    }

    @Test fun lowAccelerationRequiresMeasuredSpanAndKeepsTheSharedCooldown() {
        fun replay(rawTimes: LongProgression): List<Long> {
            val detector = MotionDetector(enhancedRules = true)
            for (at in rawTimes) detector.recordRaw(at, 0.0, 0.0, 4.9)
            return (1_000L..10_000L step 20).filter { time ->
                val magnitude = when (time) {
                    1_000L -> 12.0
                    1_200L -> 16.0
                    5_000L -> 32.0
                    else -> 0.0
                }
                detector.sample(time, magnitude, 0.0, 0.0)
            }
        }
        assertEquals(listOf(4_000L), replay(860L..920L step 20))
        assertEquals(listOf(8_000L), replay(800L..920L step 120))
    }

    @Test fun incompleteObservationCannotTriggerTheLowAccelerationPath() {
        val detector = MotionDetector(enhancedRules = true)
        for (time in 860L..920L step 20) detector.recordRaw(time, 0.0, 0.0, 4.9)
        detector.sample(1_000, 16.0, 0.0, 0.0)
        assertFalse((2_500L..5_500L step 20).any { detector.sample(it, 0.0, 0.0, 0.0) })
    }

    /** 서 있는 폰(긴 축 y가 중력 방향)에서 시작해 [endAxes] 방향으로 끝나는 움직임. 1.0초에 [impact], 이후 정지. */
    private fun replayPosture(impact: Double, endAxes: DoubleArray): Pair<List<Long>, String?> {
        val detector = MotionDetector(enhancedRules = true)
        val alerts = (0L..4_000L step 20).filter { time ->
            if (time < 1_000) detector.recordRaw(time, 0.0, 9.81, 0.0)
            else detector.recordRaw(time, endAxes[0], endAxes[1], endAxes[2])
            detector.sample(time, if (time == 1_000L) impact else 0.0, 0.0, 0.0)
        }
        return alerts to detector.lastWindow
    }

    @Test fun phoneStillUprightAfterImpactIsNotAlerted() {
        // 전화를 귀에 대거나 제자리에서 뛴 뒤처럼 폰이 서 있으면 알리지 않는다.
        val (alerts, window) = replayPosture(21.0, doubleArrayOf(0.0, 9.81, 0.0))
        assertTrue(alerts.isEmpty())
        assertTrue(window!!.contains("skipped=upright"))
    }

    @Test fun phoneLiftedToASlantWithoutDropIsNotAlerted() {
        // 손에 든 폰을 귀나 눈앞으로 들어 올린 모습: 떨어진 흔적 없이 3G보다 약하고 비스듬히(45도) 끝남.
        val (alerts, window) = replayPosture(21.0, doubleArrayOf(0.0, 6.94, 6.94))
        assertTrue(alerts.isEmpty())
        assertTrue(window!!.contains("skipped=held"))
        assertTrue(window.contains("drop=false"))
    }

    @Test fun slantedEndIsAlertedWhenImpactIsStrongOrPhoneFell() {
        assertEquals(listOf(4_000L), replayPosture(35.0, doubleArrayOf(0.0, 6.94, 6.94)).first)
        val detector = MotionDetector(enhancedRules = true)
        val alerts = (0L..4_000L step 20).filter { time ->
            when {
                time in 900L..980L -> detector.recordRaw(time, 0.0, 0.5, 0.0) // 떨어지는 동안 거의 무중력
                time < 1_000 -> detector.recordRaw(time, 0.0, 9.81, 0.0)
                else -> detector.recordRaw(time, 0.0, 6.94, 6.94)
            }
            detector.sample(time, if (time == 1_000L) 21.0 else 0.0, 0.0, 0.0)
        }
        assertEquals(listOf(4_000L), alerts)
    }

    @Test fun severeImpactIsAlertedEvenWhenPhoneEndsUpright() {
        val (alerts, _) = replayPosture(45.0, doubleArrayOf(0.0, 9.81, 0.0))
        assertEquals(listOf(4_000L), alerts)
    }

    @Test fun softFallEndingLyingIsAlerted() {
        // 1.3G 약한 충격이라도 폰이 누운 채 멈추면 알린다.
        val (alerts, window) = replayPosture(13.0, doubleArrayOf(0.0, 0.0, 9.81))
        assertEquals(listOf(4_000L), alerts)
        assertEquals("lying", window!!.substringAfter("reason="))
    }

    @Test fun softMovementEndingUprightIsNotAlerted() {
        val (alerts, _) = replayPosture(13.0, doubleArrayOf(0.0, 9.81, 0.0))
        assertTrue(alerts.isEmpty())
    }
}
