package com.safeloop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KmaHeightTest {
    @Test fun responderLineIsARangeFromTheCheckInPlace() {
        // 서버 범위를 1m 단위로 바깥쪽으로 맞춰 "출근한 곳보다"로 말한다. "1층 바닥"이라고 하지 않는다.
        assertEquals("출근한 곳보다 약 8~13m 위", kmaHeightLine(mapOf("status" to "ok", "centerM" to 10.44, "errorM" to 1.88)))
        assertEquals("출근한 곳보다 약 1m 아래~3m 위 · 정확도 낮음", kmaHeightLine(mapOf("status" to "low_accuracy", "centerM" to 0.8, "errorM" to 1.7)))
        assertEquals("출근한 곳보다 약 3~6m 아래", kmaHeightLine(mapOf("status" to "ok", "centerM" to -4.5, "errorM" to 1.2)))
    }

    @Test fun noNumberWhenTheServerCannotSay() {
        assertEquals("높이는 알 수 없어요", kmaHeightLine(mapOf("status" to "too_wide", "centerM" to null, "errorM" to null)))
        assertEquals("높이는 알 수 없어요", kmaHeightLine(mapOf("status" to "ok", "centerM" to 10.0, "errorM" to 7.0)))
        // 결과가 없거나(기상청 꺼 둠·기압계 없음) 계산 못 하면 줄을 보이지 않는다.
        assertNull(kmaHeightLine(emptyMap()))
        assertNull(kmaHeightLine(mapOf("status" to "unavailable")))
        assertNull(kmaHeightLine(mapOf("status" to "ok")))
    }

    @Test fun heightThatContradictsFloorIsNotShownAsNumber() {
        fun line(center: Double, error: Double, zone: String) = kmaHeightLine(mapOf("status" to "ok", "centerM" to center, "errorM" to error), zone)
        // 2층인데 출근한 곳보다 46~58m 아래: 찾아가는 동료에게 숫자를 주지 않는다(12/10 결정 A).
        assertEquals(HEIGHT_UNSURE, line(-52.0, 6.0, "A동 2층"))
        assertEquals(HEIGHT_UNSURE, line(40.0, 3.0, "A동 2층"))
        assertEquals(HEIGHT_UNSURE, line(20.0, 2.0, "지하 1층"))
        // 층과 맞으면 지금처럼 숫자를 쓴다.
        assertEquals("출근한 곳보다 약 3~6m 아래", line(-4.5, 1.2, "A동 2층"))
        assertEquals("출근한 곳보다 약 8~13m 위", line(10.44, 1.88, "A동 2층"))
        // 층을 모르면 검사하지 않는다.
        assertEquals("출근한 곳보다 약 46~58m 아래", line(-52.0, 6.0, "자재 야적장"))
        assertEquals("출근한 곳보다 약 46~58m 아래", kmaHeightLine(mapOf("status" to "ok", "centerM" to -52.0, "errorM" to 6.0)))
    }

    @Test fun readsFloorFromZoneName() {
        assertEquals(2, zoneFloor("A동 2층"))
        assertEquals(1, zoneFloor("101동 1층 · 설비 작업"))
        assertEquals(-1, zoneFloor("B1층"))
        assertEquals(3, zoneFloor("B동 3층"))
        assertEquals(-2, zoneFloor("지하 2층"))
        assertNull(zoneFloor("자재 야적장"))
    }
}
