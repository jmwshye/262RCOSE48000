package com.safeloop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PressureLogTest {
    private val t0 = 1_765_170_000_000L // 2025-12-08 14:00 KST

    private fun row(at: Long, hpa: Double, floor: Int?, floorH: Double? = 3.5) =
        PressureLog.Row(at, PressureLog.Role.TEST, "log", "Test Phone", hpa, 20, 0.05,
            PressureLog.Label(floor ?: 1, floorH, moving = floor == null))

    @Test fun encodeDecodeRoundTrip() {
        val r = row(t0, 1001.234, 3)
        assertEquals(r, PressureLog.decode(PressureLog.encode(r)))
        val moving = row(t0, 1001.0, null, null)
        assertEquals(moving, PressureLog.decode(PressureLog.encode(moving)))
        // 이동 중에도 떠난 층을 남긴다. 예전 기록의 "moving"도 읽는다.
        val leftThird = r.copy(label = r.label.toggleMoving())
        assertEquals(leftThird, PressureLog.decode(PressureLog.encode(leftThird)))
        assertEquals(PressureLog.Label(1, 3.5, moving = true), PressureLog.decode("$t0,TEST,log,Test Phone,1001.000,20,0.050,moving,3.500")!!.label)
        assertNull(PressureLog.decode("broken,line"))
    }

    @Test fun labelHeightFromFloorHeight() {
        assertEquals(0.0, PressureLog.Label(1, 3.5).heightM!!, 0.0)
        assertEquals(7.0, PressureLog.Label(3, 3.5).heightM!!, 0.0)
        assertEquals(-3.5, PressureLog.Label(-1, 3.5).heightM!!, 0.0)
        assertNull(PressureLog.Label(3, null).heightM)
        assertNull(PressureLog.Label(3, 3.5, moving = true).heightM)
    }

    @Test fun arrivingAfterMovingCountsFromTheFloorLeft() {
        // 3층에서 이동 중을 누르고 4층에 도착해 "한 층 위"를 누르면 4층이다(예전에는 2층이 됐다).
        val third = PressureLog.Label(3, 3.5)
        val arrived = third.toggleMoving().up()
        assertEquals(PressureLog.Label(4, 3.5), arrived)
        assertEquals("이동 중(3층에서 출발)", third.toggleMoving().text)
        // 1층 아래는 지하 1층, 지하 1층 위는 1층(0층 없음)
        assertEquals(-1, PressureLog.Label(1, null).down().floor)
        assertEquals(1, PressureLog.Label(-1, null).up().floor)
        assertEquals("지하 1층", PressureLog.Label(-1, null).text)
    }

    @Test fun mergeAttachesNearestValidKmaMinute() {
        val station = PressureLog.Station(901, "가짜관측소", 3.24)
        val kma = listOf(
            PressureLog.Kma(t0 - 60_000, 1005.0, 4.0, 2.0, true),
            PressureLog.Kma(t0, 1009.9, 4.1, 2.1, false), // 품질 검사에서 빠진 값은 붙이지 않는다
            PressureLog.Kma(t0 + 60_000, 1005.2, 4.2, 2.2, true),
        )
        val csv = PressureLog.merge(listOf(row(t0 + 20_020, 1001.0, 2), row(t0 + 20 * 60_000, 1001.0, null)), station, kma).trim().lines()
        assertEquals(PressureLog.HEADER, csv[0])
        val first = csv[1].split(',')
        assertEquals("2025-12-08T14:00:20+09:00", first[0])
        assertEquals("test", first[1])
        assertEquals("901", first[7])
        assertEquals("3.2", first[8])
        // 앞(80초 전)보다 뒤(40초 뒤) 분이 가깝다. 시각 차이는 음수로 남긴다.
        assertEquals("1005.200", first[9])
        assertEquals("-40", first[11])
        assertEquals("2", first[14])
        assertEquals("3.50", first[15])
        // 5분 안에 기상청 값이 없으면 기상청 칸은 비운다. 이동 중은 정답 높이가 없다.
        val second = csv[2].split(',')
        assertEquals("", second[7]); assertEquals("", second[9])
        assertEquals("moving", second[14]); assertEquals("", second[15])
    }

    @Test fun parsesServerSeries() {
        val (station, readings) = PressureLog.parseSeries(mapOf(
            "station" to mapOf("stn" to 901, "name" to "가짜관측소", "distanceKm" to 3.2),
            "readings" to listOf(mapOf("observedAt" to "2025-12-08T05:00:00.000Z", "pa" to 1005.1, "ta" to 4.0, "ws10" to null, "valid" to true)),
        ))
        assertEquals(901, station!!.stn)
        assertEquals(PressureLog.Kma(t0, 1005.1, 4.0, null, true), readings.single())
        assertNull(PressureLog.parseSeries(mapOf("station" to null, "readings" to emptyList<Any>())).first)
    }

    @Test fun chunksRespectServerLimit() {
        val day = 24 * 3_600_000L
        assertEquals(listOf(t0 to t0 + day, t0 + day to t0 + day + 1000), PressureLog.chunks(t0, t0 + day + 1000))
    }
}
