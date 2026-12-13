package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class BleRangeTest {
    @Test fun strongerSignalMeansShorterRange() {
        assertEquals(1.0, BleRange.distanceM(BleRange.RSSI_AT_1M), 1e-9)
        assertTrue(BleRange.distanceM(-70.0) < BleRange.distanceM(-85.0))
        val near = BleRange.Estimate(-65.0, BleRange.Trend.STEADY)
        assertTrue(near.fromM < near.toM)
        assertEquals(4, near.bars)
    }

    @Test fun weakSignalIsNotTurnedIntoADistance() {
        val far = BleRange.Estimate(-97.0, BleRange.Trend.STEADY)
        assertTrue(far.weak)
        assertNull(BleRange.rangeText(far))
        assertEquals("신호가 약해요", BleRange.trendText(far))
    }

    @Test fun rangeTextIsARangeNotASingleNumber() {
        assertEquals("약 2~7m 안", BleRange.rangeText(BleRange.Estimate(-77.0, BleRange.Trend.STEADY)))
        assertEquals("2m 안", BleRange.rangeText(BleRange.Estimate(-60.0, BleRange.Trend.STEADY)))
    }

    @Test fun trackerUsesMedianAndIgnoresOneSpike() {
        val t = BleTracker()
        listOf(-80, -81, -50, -80, -79).forEachIndexed { i, r -> t.push(r, i * 500L) }
        assertEquals(-80.0, t.current(2_000L)!!.rssi, 1e-9)
    }

    @Test fun trackerSeesApproachAndDropsStaleSignal() {
        val t = BleTracker()
        for (i in 0..5) t.push(-90 + i * 3, i * 1_000L)
        assertEquals(BleRange.Trend.CLOSER, t.current(5_000L)!!.trend)
        assertNull(t.current(5_000L + BleRange.STALE_MS + 1))
    }

    @Test fun eachCallHasItsOwnSignalName() {
        assertEquals(BleRange.serviceUuid("a"), BleRange.serviceUuid("a"))
        assertNotEquals(BleRange.serviceUuid("a"), BleRange.serviceUuid("b"))
    }
}
