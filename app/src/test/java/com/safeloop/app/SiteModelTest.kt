package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class SiteModelTest {
    private fun shot(i: Int, floor: Int = 1, zone: String = "동측", heading: Float? = 0f, pressure: Float? = null, lat: Double? = null, lng: Double? = null) =
        SiteShot("s$i", "/p$i.jpg", i * 1000L, floor, zone, heading, 0f, pressure, lat, lng, 5f)

    @Test fun detailGrowsWithMorePhotosAndNeverDrops() {
        var previous = 0
        (1..30).forEach { n ->
            val detail = SiteModel((1..n).map { shot(it, heading = (it * 45f) % 360) }).detail
            assertTrue("n=$n $previous -> $detail", detail >= previous); previous = detail
        }
        assertEquals(0, SiteModel(emptyList()).detail)
        assertTrue(SiteModel(listOf(shot(1))).detail in 1..20)
    }

    @Test fun moreAnglesAndZonesRaiseDetailForTheSamePhotoCount() {
        val oneDirection = SiteModel((1..8).map { shot(it, heading = 0f) }).detail
        val allDirections = SiteModel((1..8).map { shot(it, heading = it * 45f) }).detail
        val twoFloors = SiteModel((1..8).map { shot(it, floor = if (it % 2 == 0) 2 else 1, zone = if (it % 4 < 2) "동측" else "서측", heading = it * 45f) }).detail
        assertTrue(allDirections > oneDirection)
        assertTrue(twoFloors > oneDirection)
    }

    @Test fun pressurePicksTheFloorAndGpsPicksTheZone() {
        val model = SiteModel(listOf(
            shot(1, 1, "출입구", pressure = 1013.0f, lat = 37.5440, lng = 127.0560),
            shot(2, 1, "출입구", pressure = 1013.1f, lat = 37.5440, lng = 127.0561),
            shot(3, 2, "동측", pressure = 1012.6f),
            shot(4, 2, "서측", pressure = 1012.6f), shot(5, 2, "서측", pressure = 1012.65f),
        ))
        val second = model.guess(1012.62f, null, null, null)
        assertEquals(2, second.floor); assertEquals("서측", second.zone); assertEquals("낮음", second.confidence)
        val ground = model.guess(1013.05f, 37.5440, 127.0560, 8f)
        assertEquals(1, ground.floor); assertEquals("출입구", ground.zone); assertEquals("보통", ground.confidence)
        assertNull(model.guess(1020f, null, null, null).floor)
        assertEquals("없음", SiteModel(emptyList()).guess(1013f, null, null, null).confidence)
        assertEquals("2층 서측 · 추정", second.label())
    }

    @Test fun stationsStackFloorsAndKeepGpsDistances() {
        val model = SiteModel(listOf(shot(1, 1, "a", lat = 37.5, lng = 127.0), shot(2, 3, "a", lat = 37.5, lng = 127.0001), shot(3, 2, "b")))
        val byId = model.stations.associateBy { it.shot.id }
        assertEquals(0.0, byId.getValue("s1").z, 1e-9)
        assertEquals(2 * FLOOR_METERS, byId.getValue("s2").z, 1e-9)
        assertEquals(8.8, byId.getValue("s2").x, 0.3)
        assertEquals(FLOOR_METERS, byId.getValue("s3").z, 1e-9)
    }

    @Test fun projectionTurnsWithYawAndLiftsHigherFloors() {
        val (x0, y0) = projectPoint(10.0, 0.0, 0.0, 0.0)
        val (x90, _) = projectPoint(10.0, 0.0, 0.0, 90.0)
        val (_, yUp) = projectPoint(10.0, 0.0, FLOOR_METERS, 0.0)
        assertEquals(10.0, x0, 1e-9); assertEquals(0.0, x90, 1e-9); assertTrue("higher floors sit higher on screen", yUp > y0)
        assertEquals(7, headingSector(359f)); assertEquals(0, headingSector(10f)); assertEquals(4, headingSector(180f)); assertEquals(1, headingSector(-300f))
    }
}
