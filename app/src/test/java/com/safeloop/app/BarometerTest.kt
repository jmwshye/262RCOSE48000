package com.safeloop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BarometerTest {
    @Test fun medianIgnoresOneSpikeAndReportsSpread() {
        val r = Barometer.summarize(listOf(0L to 1000.10f, 200L to 1000.12f, 400L to 1003.0f, 600L to 1000.08f, 800L to 1000.11f))!!
        assertEquals(1000.11, r.hpa, 0.001)
        assertEquals(5, r.samples)
        // 튄 값도 흔들림에 들어간다. 서버가 0.3hPa 넘는 흔들림을 버린다.
        assertEquals(2.92, r.spreadHpa, 0.001)
    }

    @Test fun evenCountUsesMiddleTwo() {
        val r = Barometer.summarize(listOf(0L to 1000f, 1L to 1001f, 2L to 1002f, 3L to 1003f))!!
        assertEquals(1001.5, r.hpa, 0.001)
    }

    @Test fun samplesNearAProximityChangeAreDropped() {
        // 3000ms에 주머니에 넣었다. 앞뒤 1초(2000~4000ms)의 흔들린 값은 모두 빠진다.
        val samples = (0..10).map { it * 500L to if (it in 4..8) 999.5f else 1000.0f }
        val r = Barometer.summarize(samples, proximityChanges = listOf(3000L))!!
        assertEquals(6, r.samples)
        assertEquals(0.0, r.spreadHpa, 0.001)
        assertEquals(1000.0, r.hpa, 0.001)
    }

    @Test fun impactReadingLeavesOutTheFall() {
        // 6m 위(약 0.72hPa 낮음)에 있다가 5000ms에 떨어졌다. 감지는 8000ms. 충격 전 값이 섞이면 흔들림이 0.72hPa가 된다.
        val samples = (0..40).map { it * 200L to if (it * 200L < 5000) 999.28f else 1000.0f }
        val r = Barometer.afterImpact(samples, impactAt = 5000)!!
        assertEquals(1000.0, r.hpa, 0.001)
        assertEquals(0.0, r.spreadHpa, 0.001)
        // 충격 뒤 자리 잡는 0.5초는 뺀다.
        assertEquals(samples.count { it.first >= 5000 + Barometer.IMPACT_SETTLE_MS }, r.samples)
    }

    @Test fun outOfRangeAndEmptyGiveNothing() {
        assertNull(Barometer.summarize(emptyList()))
        assertNull(Barometer.summarize(listOf(0L to 0f, 1L to Float.NaN, 2L to 2000f)))
    }

    @Test fun bodyMatchesServerSchema() {
        val body = Barometer.Reading(1000.12345, 25, 0.04, 0).body(1_765_170_000_000)
        assertEquals(setOf("hpa", "samples", "spreadHpa", "capturedAt"), body.keys)
        assertEquals(1000.123, body["hpa"])
        assertEquals("2025-12-08T05:00:00Z", body["capturedAt"])
    }
}
