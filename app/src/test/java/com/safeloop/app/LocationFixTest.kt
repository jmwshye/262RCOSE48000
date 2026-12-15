package com.safeloop.app

import android.location.Location
import android.location.LocationManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocationFixTest {
    private fun fix(provider: String, atSeconds: Long) = Location(provider).apply { elapsedRealtimeNanos = atSeconds * 1_000_000_000L }

    @Test fun usesNewestFixWithinTwoMinutes() {
        val now = 1_000L * 1_000_000_000L
        val watched = fix("fused", 990)
        val stale = fix("gps", 800)
        // 감시 중 받은 위치가 다른 앱의 오래된 위치보다 우선한다(U12).
        assertSame(watched, freshestFix(listOf(stale, watched), now))
        // 2분이 지난 위치만 있으면 사건 위치를 비워 둔다.
        assertNull(freshestFix(listOf(stale), now))
        // 지금보다 뒤 시각은 믿지 않는다.
        assertNull(freshestFix(listOf(fix("gps", 1_001)), now))
    }

    @Test fun prefersDeviceChosenLocation() {
        assertEquals(LocationManager.FUSED_PROVIDER, locationProviders(31).first())
        assertEquals(listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER), locationProviders(30))
    }
}
