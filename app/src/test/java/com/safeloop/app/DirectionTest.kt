package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class DirectionTest {
    @Test fun gridIsSkippedWhenThePointsAreFarApart() {
        // 현장 안(반폭 100m, 판 반폭 150px): 50m 칸이 75px라 그린다.
        assertTrue(gridVisible(50f, 150f / 100f))
        // GPS가 엉뚱한 곳(반폭 4,400km)을 잡으면 200m 칸이 1픽셀도 안 돼 그리지 않는다. 그리면 화면이 멈췄다.
        assertFalse(gridVisible(200f, 150f / 4_400_000f))
    }

    @Test fun relativeWrapsAroundNorth() {
        assertEquals(20f, Direction.relative(10f, 350f), 0.01f)
        assertEquals(-20f, Direction.relative(350f, 10f), 0.01f)
        assertEquals(-180f, Direction.relative(180f, 0f), 0.01f)
    }

    @Test fun turnTextSaysAheadInsideCone() {
        assertEquals("앞쪽이에요", Direction.turnText(25f))
        assertEquals("오른쪽으로 약 90°", Direction.turnText(88f))
        assertEquals("왼쪽으로 약 50°", Direction.turnText(-46f))
        assertEquals("뒤쪽이에요", Direction.turnText(170f))
    }

    @Test fun displayedDistanceIsRounded() {
        assertEquals("약 25m", Direction.distanceText(23.4f))
        assertEquals("약 5m", Direction.distanceText(1.2f))
        assertEquals("약 130m", Direction.distanceText(127f))
        // 위치가 크게 틀려도 읽을 수 있게 km로(에뮬레이터 기본 GPS가 해외라 8,898km가 나온 일)
        assertEquals("약 1.2km", Direction.distanceText(1234f))
        assertEquals("약 8,899km", Direction.distanceText(8_898_530f))
    }

    @Test fun gridStaysReadableAtAnyScale() {
        // 현장 크기에서는 예전과 같은 5·10·20·50·100·200m
        assertEquals(5f, Direction.gridStepM(3f), 0f)
        assertEquals(20f, Direction.gridStepM(12f), 0f)
        assertEquals(200f, Direction.gridStepM(150f), 0f)
        // 틀이 수천 km면 칸도 커진다. 예전에는 200m에 멈춰 한 칸이 1px보다 작아져 선 수만 개를 매 프레임 그리다 화면이 멈췄다.
        val half = 300f / 2 // 판 반쪽 px
        val px = half / 4_450_000f // 틀 반쪽 4,450km
        val step = Direction.gridStepM(48f / px)
        assertTrue(step * px >= 48f)
        assertTrue(step * px < 48f * 5)
        assertEquals("2,000km", Direction.lengthText(2_000_000f))
        assertEquals(5f, Direction.gridStepM(Float.NaN), 0f)
    }

    @Test fun guidanceRequiresTwoValidAccuraciesAndEnoughSeparation() {
        assertEquals(20f, Direction.combinedAccuracy(8f, 12f)!!, 0f)
        assertNull(Direction.combinedAccuracy(null, 5f))
        assertNull(Direction.combinedAccuracy(5f, null))
        assertNull(Direction.combinedAccuracy(-1f, 5f))
        assertNull(Direction.combinedAccuracy(5f, Float.NaN))
        assertTrue(Direction.directionReliable(100f, 60f))
        assertFalse(Direction.directionReliable(99.99f, 60f))
        assertFalse(Direction.directionReliable(200f, 60.01f))
        assertFalse(Direction.directionReliable(0f, 0f))
        assertFalse(Direction.directionReliable(100f, null))
        assertFalse(Direction.directionReliable(100f, Float.POSITIVE_INFINITY))
    }

    @Test fun distanceCanBeShownWithoutDirection() {
        assertTrue(Direction.distanceReliable(70f, 55f))
        assertFalse(Direction.directionReliable(70f, 55f))
        assertTrue(Direction.distanceReliable(120f, 100f))
        assertFalse(Direction.directionReliable(120f, 100f))
        assertFalse(Direction.distanceReliable(120f, 100.01f))
        assertFalse(Direction.distanceReliable(120f, null))
        assertFalse(Direction.distanceReliable(0f, 1f))
        assertFalse(Direction.distanceReliable(Float.NaN, 1f))
    }

    @Test fun proximityCueGetsLouderAndLevelsOffWithinLocationError() {
        val distant = Direction.proximityVolume(100f, 3f)
        val approaching = Direction.proximityVolume(30f, 3f)
        val nearby = Direction.proximityVolume(5f, 3f)
        assertTrue(distant < approaching && approaching < nearby)
        assertEquals(0.12f, distant, 0.001f)
        assertEquals(0.75f, nearby, 0.001f)
        assertEquals(approaching, Direction.proximityVolume(5f, 30f), 0.001f)
    }

    @Test fun acceptedResponderCanReadDistanceAndTurnTowardTheIncident() {
        val accuracy = Direction.combinedAccuracy(4f, 5f)
        assertTrue(Direction.directionReliable(30f, accuracy))
        assertEquals("약 30m", Direction.distanceText(30f))
        assertEquals("오른쪽으로 약 90°", Direction.turnText(Direction.relative(180f, 90f)))
    }

    @Test fun offsetPlacesPreviewTargetAtGivenDistanceAndBearing() {
        val (lat, lng) = Direction.offset(37.5665, 126.9780, 45.0, 25.0)
        // 같은 계산식(구면)으로 되돌려 거리·방향을 확인한다.
        val dLat = Math.toRadians(lat - 37.5665); val dLng = Math.toRadians(lng - 126.9780)
        val north = dLat * 6_371_000; val east = dLng * 6_371_000 * Math.cos(Math.toRadians(37.5665))
        assertEquals(25.0, Math.hypot(north, east), 0.2)
        assertEquals(45.0, Math.toDegrees(Math.atan2(east, north)), 0.5)
    }

    @Test fun previewTargetStaysBeyondLocationError() {
        assertEquals(25.0, Direction.previewMeters(null), 0.0)
        assertEquals(60.0, Direction.previewMeters(20f), 0.0)
        assertEquals(150.0, Direction.previewMeters(500f), 0.0)
        assertTrue(Direction.directionReliable(Direction.previewMeters(20f).toFloat(), 20f))
    }

    @Test fun frameHoldsBothPointsAndKeepsTargetWhereItHappened() {
        val target = 37.5665 to 126.9780
        val me = Direction.offset(target.first, target.second, 225.0, 80.0) // 동료에서 남서쪽 80m
        val frame = Direction.frameFor(listOf(target, me))
        assertTrue(frame.holds(target.first, target.second))
        assertTrue(frame.holds(me.first, me.second))
        // 빨강은 틀 가운데가 아니라 북동쪽에 있다.
        val (e, n) = frame.local(target.first, target.second)
        assertTrue(e > 10 && n > 10)
        // 걸어서 동료 쪽으로 가도 틀은 그대로이고, 내 점만 다가간다.
        val closer = Direction.offset(target.first, target.second, 225.0, 20.0)
        assertTrue(frame.holds(closer.first, closer.second))
        val (ce, cn) = frame.local(closer.first, closer.second)
        assertEquals(20.0, Math.hypot(e - ce, n - cn), 0.5)
    }

    @Test fun frameHasMinimumSize() {
        assertEquals(30.0, Direction.frameFor(listOf(37.5 to 127.0)).halfSpanM, 0.0)
    }

    @Test fun smoothingCrossesNorthTheShortWay() {
        val s = Direction.smooth(350f, 10f, keep = 0.5f)
        assertEquals(0f, if (s > 180) s - 360 else s, 0.01f)
        assertEquals(90f, Direction.smooth(null, 450f), 0.01f)
    }

    @Test fun magneticHeadingIsTurnedToTrueNorth() {
        // 서울 편각 약 -8.8도: 자북 기준 5도는 진북 기준 356.2도
        assertEquals(356.2f, Direction.trueHeading(5f, -8.8f), 0.01f)
        assertEquals(10f, Direction.trueHeading(370f, 0f), 0.01f)
    }

    @Test fun walkingPullsTowardGpsCourseOnlyWhenTrustworthy() {
        // 서 있거나 위치가 흐리면 나침반 그대로
        assertEquals(100f, Direction.fuseCourse(100f, 60f, 0.3f, 5f)!!, 0.01f)
        assertEquals(100f, Direction.fuseCourse(100f, 60f, 2f, 40f)!!, 0.01f)
        // 빠르게 걸으면 진행 방향 쪽으로 70% 당긴다(철골 옆 나침반 틀어짐 보정)
        assertEquals(72f, Direction.fuseCourse(100f, 60f, 2f, 5f)!!, 0.01f)
        // 북쪽을 넘어도 짧은 쪽으로 섞는다
        assertEquals(11f, Direction.fuseCourse(350f, 20f, 2f, 5f)!!, 0.01f)
        // 옆걸음·뒷걸음처럼 크게 다르면 섞지 않는다
        assertEquals(100f, Direction.fuseCourse(100f, 280f, 2f, 5f)!!, 0.01f)
        // 나침반이 없으면 빠르게 걸을 때만 진행 방향을 쓴다
        assertEquals(60f, Direction.fuseCourse(null, 60f, 2f, 5f)!!, 0.01f)
        assertEquals(null, Direction.fuseCourse(null, 60f, 1f, 5f))
    }
}
