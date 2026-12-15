package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class EnRouteTest {
    private val square = listOf(Pt(0.0, 0.0), Pt(10.0, 0.0), Pt(10.0, 10.0), Pt(0.0, 10.0))
    // ㄷ자(오목) 건물: 가운데 홈(4~6m, 위쪽 5m부터)은 바깥이다.
    private val notch = listOf(Pt(0.0, 0.0), Pt(10.0, 0.0), Pt(10.0, 10.0), Pt(6.0, 10.0), Pt(6.0, 5.0), Pt(4.0, 5.0), Pt(4.0, 10.0), Pt(0.0, 10.0))

    @Test fun pointInPolygonHandlesConcaveShapes() {
        assertTrue(PlanGeo.contains(square, Pt(5.0, 5.0)))
        assertFalse(PlanGeo.contains(square, Pt(11.0, 5.0)))
        assertTrue(PlanGeo.contains(notch, Pt(2.0, 8.0)))
        assertFalse(PlanGeo.contains(notch, Pt(5.0, 8.0)))
    }

    @Test fun signedDistanceIsPositiveInsideAndNegativeOutside() {
        assertEquals(2.0, PlanGeo.signedDistM(square, Pt(2.0, 5.0)), 1e-9)
        assertEquals(-3.0, PlanGeo.signedDistM(square, Pt(13.0, 5.0)), 1e-9)
    }

    @Test fun targetZonePrefersTheBuildingNamedInTheCallZone() {
        val plan = EnRouteDemo.plan
        val frame = PlanGeo.frameFor(plan)!!
        // 이름이 맞으면 좌표와 상관없이 그 동이다. "101동"이 "1동"보다 길게 맞는다.
        assertEquals("102동", PlanGeo.targetZone(plan, frame, "102동 2층 · 형틀", EnRouteDemo.target, 8.0)?.name)
        // 이름이 없으면 사고 좌표를 담은 동
        assertEquals("101동", PlanGeo.targetZone(plan, frame, "부지 정리", EnRouteDemo.target, 8.0)?.name)
        // 동 밖 먼 곳이면 없다
        assertNull(PlanGeo.targetZone(plan, frame, "부지 정리", EnRouteDemo.geo(-70.0, -50.0), 8.0))
    }

    @Test fun parsesThePlanTheServerSends() {
        val p = { lat: Double, lng: Double -> mapOf("latitude" to lat, "longitude" to lng) }
        val plan = parseSitePlan(mapOf(
            "boundary" to listOf(p(37.0, 127.0), p(37.001, 127.0), p(37.001, 127.001)),
            "zones" to listOf(
                mapOf("id" to "z1", "name" to "101동", "polygon" to listOf(p(37.0, 127.0), p(37.0002, 127.0), p(37.0002, 127.0002)), "floorsAbove" to 5, "floorHeightM" to 3.2),
                mapOf("id" to "bad", "name" to "선", "polygon" to listOf(p(37.0, 127.0), p(37.0, 127.1))),
            ),
            "updatedAt" to "2026-12-12T00:00:00Z",
        ))!!
        assertEquals(3, plan.boundary.size)
        assertEquals(listOf("101동"), plan.zones.map { it.name })
        assertEquals(3.2, plan.zones[0].floorHeightM!!, 1e-9)
        assertNull(parseSitePlan(null))
        assertNull(parseSitePlan(mapOf("boundary" to emptyList<Any>(), "zones" to emptyList<Any>())))
    }

    @Test fun markerTrackDropsJumpsAndFollowsAccurateFixes() {
        val t = MarkerTrack()
        assertEquals(Pt(0.0, 0.0), t.push(Pt(0.0, 0.0), 5.0, 0))
        // 2초 만에 50m는 걸을 수 없다(3m/s×2s + 오차 5m)
        assertNull(t.push(Pt(50.0, 0.0), 5.0, 2_000))
        // 정확한 값(오차 4m)은 바로 따라간다
        assertEquals(4.0, t.push(Pt(4.0, 0.0), 4.0, 4_000)!!.e, 1e-9)
        // 오차가 큰 값(32m)은 4분의 1만 따라간다
        assertEquals(5.0, t.push(Pt(8.0, 0.0), 32.0, 6_000)!!.e, 1e-9)
    }

    @Test fun markerTrackAcceptsARealMoveAfterThreeRejections() {
        val t = MarkerTrack()
        t.push(Pt(0.0, 0.0), 5.0, 0)
        assertNull(t.push(Pt(80.0, 0.0), 5.0, 2_000))
        assertNull(t.push(Pt(80.0, 0.0), 5.0, 4_000))
        assertNotNull(t.push(Pt(80.0, 0.0), 5.0, 6_000))
    }

    @Test fun trailKeepsOnlyMovesOverTwoMeters() {
        val trail = Trail()
        trail.add(Pt(0.0, 0.0)); trail.add(Pt(1.0, 0.0)); trail.add(Pt(3.0, 0.0))
        assertEquals(2, trail.points.size)
    }

    @Test fun zoneGateOpensAfterTwoFixesInsideAndStaysOpenIndoors() {
        val g = ZoneGate()
        assertFalse(g.step(1.0, 8.0))
        assertTrue(g.step(1.0, 8.0))
        // 실내에서 오차가 커지거나 위치가 끊겨도 접지 않는다
        assertTrue(g.step(-40.0, 60.0))
        assertTrue(g.step(null, null))
        // 테두리에서 20m 넘게 3번 연속 멀어지면 접는다
        assertTrue(g.step(-25.0, 8.0)); assertTrue(g.step(-25.0, 8.0)); assertFalse(g.step(-25.0, 8.0))
    }

    @Test fun zoneGateOpensIndoorsWithTheUsualIndoorGpsError() {
        // 실제 폰(12/12): 건물 안 GPS 오차 49m. 점 가운데가 동 안이면 연다.
        val g = ZoneGate()
        assertFalse(g.step(5.0, 49.0))
        assertTrue(g.step(5.0, 49.0))
        // 오차 30m가 넘으면 점 가운데가 밖(-5m)인 값은 안으로 세지 않는다
        val edge = ZoneGate()
        repeat(3) { assertFalse(edge.step(-5.0, 49.0)) }
        // 60m 넘게 틀린 값으로는 열지 않는다
        val far = ZoneGate()
        repeat(3) { assertFalse(far.step(5.0, 80.0)) }
    }

    @Test fun climbingStairsOpensTheSectionNearTheBuilding() {
        // 계단으로 3m 넘게 올랐고, 오차(80m) 안에서 동에 닿으면 바로 연다
        assertTrue(ZoneGate().step(-40.0, 80.0, climbM = 3.5))
        // 덜 올랐으면 열지 않는다
        assertFalse(ZoneGate().step(-40.0, 80.0, climbM = 1.5))
        // 다른 건물(200m 밖)에서 오른 것이면 열지 않는다
        assertFalse(ZoneGate().step(-200.0, 20.0, climbM = 6.0))
    }

    @Test fun zoneGateDoesNotFlickerAtTheEdge() {
        val g = ZoneGate()
        g.step(0.0, 5.0); g.step(0.0, 5.0)
        repeat(10) { assertTrue(g.step(if (it % 2 == 0) -6.0 else 2.0, 5.0)) }
    }

    @Test fun heightDifferenceAddsBothErrorsAndTheCheckInAllowance() {
        val d = EnRouteHeight.diff(FloorEstimate.Height(9.0, 2.0), FloorEstimate.Height(1.0, 0.8))
        assertEquals(8.0, d.centerM, 1e-9)
        assertEquals(3.8, d.errorM, 1e-9)
        assertEquals("위로 약 4~12m", EnRouteHeight.instruction(d))
        assertEquals("아래로 약 5~7m", EnRouteHeight.instruction(FloorEstimate.Height(-6.0, 1.0)))
        assertEquals("비슷한 높이예요", EnRouteHeight.instruction(FloorEstimate.Height(1.0, 2.5)))
        // 범위가 12m보다 넓으면 말하지 않는다
        assertNull(EnRouteHeight.instruction(FloorEstimate.Height(20.0, 9.0)))
    }

    @Test fun floorNoteOnlyForBuildingsWithFloorHeight() {
        val d = FloorEstimate.Height(9.0, 1.0)
        assertNull(EnRouteHeight.floorNote(d, PlanZone("a", "101동", emptyList())))
        assertEquals("(약 3층 위)", EnRouteHeight.floorNote(d, PlanZone("a", "101동", emptyList(), floorHeightM = 3.0)))
    }

    @Test fun myHeightUsesTheSameReferenceAsTheTargetPhone() {
        val base = FloorEstimate.Baseline(1013.0, 0L)
        // 1hPa 낮으면 약 8.3m 위. 출근한 곳 기준이라 폰을 든 높이(1m)는 더하지 않는다.
        val h = EnRouteHeight.mine(base, 1012.0, 0L)!!
        assertEquals(FloorEstimate.HPA_M, h.centerM, 1e-9)
        assertNull(EnRouteHeight.mine(null, 1012.0, 0L))
        assertEquals(FloorEstimate.HPA_M, EnRouteHeight.climb(base, 1012.0)!!, 1e-9)
        assertEquals("수락 뒤 약 3m 올라왔어요", EnRouteHeight.climbText(3.2))
    }

    @Test fun demoScriptEndsInsideTheTargetBuildingAfterClimbing() {
        val frame = PlanGeo.frameFor(EnRouteDemo.plan)!!
        val zone = EnRouteDemo.plan.zones.first { it.name == "101동" }.polygon.map { PlanGeo.local(frame, it) }
        val start = EnRouteDemo.at(0)
        val end = EnRouteDemo.at(EnRouteDemo.LENGTH_MS)
        assertFalse(PlanGeo.contains(zone, PlanGeo.local(frame, start.pos)))
        assertTrue(PlanGeo.contains(zone, PlanGeo.local(frame, end.pos)))
        assertEquals(9.0, end.climbM, 1e-9)
        // 20~25초는 오차가 커서 방향을 숨기는 장면이다
        assertTrue(EnRouteDemo.at(22_000).accuracyM > 60)
        assertEquals(EnRouteDemo.at(1_000), EnRouteDemo.at(1_000))
    }

    // 12/13: 기상청 + 두 폰 직접 비교
    private val t0 = 1_800_000_000_000L
    private fun b(hpa: Double, at: Long) = FloorEstimate.Baseline(hpa, at)

    @Test fun directPairCancelsSensorOffsetAndFindsHeight() {
        // 두 폰은 같은 곳·같은 때 출근. 사고 폰 센서가 0.8hPa 높게 읽는다. 사고 폰이 1.5m 위 → 기압 약 0.18hPa 낮음.
        val pair = PairReading(incident = b(1013.0 + 0.8 - 1.5 / FloorEstimate.HPA_M, t0 + 60_000), checkIn = b(1013.0 + 0.8, t0))
        val d = EnRouteHeight.direct(pair, b(1013.0, t0), 1013.0, t0 + 120_000)!!
        assertEquals(1.5, d.centerM, 0.05)
        assertTrue(d.errorM < 3.0)
    }

    @Test fun directPairNeedsCloseCheckIns() {
        val pair = PairReading(b(1012.0, t0), b(1013.0, t0))
        assertNull(EnRouteHeight.direct(pair, b(1013.0, t0 + 2 * 3_600_000), 1013.0, t0))
        assertNull(EnRouteHeight.direct(PairReading(b(1012.0, t0), null), b(1013.0, t0), 1013.0, t0))
    }

    @Test fun weatherDriftRemovedFromMyHeight() {
        // 출근 뒤 3시간, 날씨로 기압이 1hPa 떨어졌고 나는 그대로 → 보정하면 높이 약 0
        val raw = EnRouteHeight.mine(b(1013.0, t0), 1012.0, t0 + 3 * 3_600_000)!!
        val fixed = EnRouteHeight.mine(b(1013.0, t0), 1012.0, t0 + 3 * 3_600_000, weatherDriftHpa = -1.0)!!
        assertTrue(raw.centerM > 7.0)
        assertEquals(0.0, fixed.centerM + FloorEstimate.BASELINE_PHONE_M - FloorEstimate.BASELINE_PHONE_M, 0.3)
        assertTrue(fixed.errorM < raw.errorM)
    }

    @Test fun fuseLeansOnTheTighterEstimate() {
        val f = EnRouteHeight.fuse(listOf(FloorEstimate.Height(10.0, 1.0), FloorEstimate.Height(0.0, 10.0)))!!
        assertTrue(f.centerM > 9.0)
        assertTrue(f.errorM <= 1.0)
        assertNull(EnRouteHeight.fuse(emptyList()))
        assertEquals(3.0, EnRouteHeight.fuse(listOf(FloorEstimate.Height(3.0, 2.0)))!!.centerM, 0.0)
    }
}
