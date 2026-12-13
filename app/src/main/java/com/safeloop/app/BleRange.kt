package com.safeloop.app

import java.util.UUID
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * 건물 안에서 GPS가 흐려질 때 쓰는 블루투스 거리 추정. 안드로이드 코드가 없어 단위 테스트에서 그대로 쓴다.
 * 사고를 감지한 폰이 블루투스 신호를 내고, 가는 사람 폰이 그 세기(RSSI)를 읽어 "약 몇 m 안"인지 범위로 바꾼다.
 * 방향은 알 수 없다(거리만). 벽·몸·주머니에 따라 크게 달라지므로 항상 범위로 쓰고 시스템 추정으로 표시한다.
 */
object BleRange {
    /** 1m 떨어졌을 때의 세기(dBm). 폰마다 달라 실측으로 맞출 값이다(가정). */
    const val RSSI_AT_1M = -62.0
    /** 거리에 따라 약해지는 정도. 실내는 2.5~3.5가 흔하다(가정). */
    const val PATH_LOSS = 2.5
    /** 같은 자리에서도 흔들리는 폭(dB). 범위의 양 끝을 이만큼 벌린다. */
    const val SPREAD_DB = 6.0
    /** 이보다 오래 신호가 없으면 끊긴 것으로 본다. */
    const val STALE_MS = 8_000L
    /** 범위 끝이 이보다 멀면 "신호가 약해요"로만 쓴다. */
    const val FAR_M = 30.0

    enum class Trend { CLOSER, FARTHER, STEADY }

    /** 이 거리 안이면 도착이 가깝다고 보고 '도착했어요'를 강조한다(기록은 사람이 누른다). */
    const val ARRIVE_M = 3.0

    /** 높게 보내도록 정한 폰이 흔히 싣는 송신 세기(dBm). RSSI_AT_1M은 이 세기 기준의 가정값이다. */
    const val TX_REF = 1

    /** 보내는 폰이 실은 송신 세기만큼 1m 세기를 옮긴다(폰마다 송신 세기가 달라서). 없거나 이상한 값이면 가정값. */
    fun oneMeter(txPower: Int?): Double = txPower?.takeIf { it in -30..20 }?.let { RSSI_AT_1M + (it - TX_REF).coerceIn(-10, 10) } ?: RSSI_AT_1M

    /** GPS 오차보다 블루투스 범위가 좁으면 거리는 블루투스로 쓰고, GPS로 낸 방향은 믿지 않는다. */
    fun preferOverGps(e: Estimate?, gpsAccuracyM: Double?): Boolean =
        e != null && !e.weak && (gpsAccuracyM == null || e.toM < gpsAccuracyM)

    fun nearArrival(e: Estimate?): Boolean = e != null && !e.weak && e.toM <= ARRIVE_M

    data class Estimate(val rssi: Double, val trend: Trend, val oneMeterRssi: Double = RSSI_AT_1M) {
        val fromM get() = distanceM(rssi + SPREAD_DB, oneMeterRssi)
        val toM get() = distanceM(rssi - SPREAD_DB, oneMeterRssi)
        val weak get() = toM > FAR_M
        /** 신호 막대 1~4칸 */
        val bars get() = when { rssi >= -70 -> 4; rssi >= -80 -> 3; rssi >= -90 -> 2; else -> 1 }
    }

    fun distanceM(rssi: Double, oneMeterRssi: Double = RSSI_AT_1M): Double = 10.0.pow((oneMeterRssi - rssi) / (10 * PATH_LOSS))

    /** 예: "약 3~8m 안", "2m 안". 약하면 null(거리로 쓰지 않는다). */
    fun rangeText(e: Estimate): String? {
        if (e.weak) return null
        val to = max(2, e.toM.roundToInt())
        val from = max(1, e.fromM.roundToInt())
        return if (to <= 2 || from >= to) "${to}m 안" else "약 ${from}~${to}m 안"
    }

    fun trendText(e: Estimate): String = when {
        e.weak -> "신호가 약해요"
        e.trend == Trend.CLOSER -> "가까워지는 중"
        e.trend == Trend.FARTHER -> "멀어지는 중"
        else -> "신호 잡힘"
    }

    /** 호출마다 다른 신호 이름. 사람·기기 정보는 담지 않는다. */
    fun serviceUuid(incidentId: String): UUID = UUID.nameUUIDFromBytes("safeloop-call:$incidentId".toByteArray())
}

/** 읽은 세기를 모아 가운데 값으로 고르고, 3초 전과 견줘 가까워지는지 본다. */
class BleTracker {
    private val samples = ArrayDeque<Pair<Long, Int>>()
    private var txPower: Int? = null

    fun push(rssi: Int, atMs: Long, tx: Int? = null) {
        if (tx != null) txPower = tx
        samples.addLast(atMs to rssi)
        while (samples.isNotEmpty() && atMs - samples.first().first > BleRange.STALE_MS) samples.removeFirst()
    }

    fun current(nowMs: Long): BleRange.Estimate? {
        val live = samples.filter { nowMs - it.first <= BleRange.STALE_MS }
        if (live.isEmpty()) return null
        val recent = live.filter { nowMs - it.first <= 3_000L }.ifEmpty { live.takeLast(1) }
        val older = live.filter { nowMs - it.first > 3_000L }
        val now = median(recent.takeLast(5).map { it.second })
        val trend = if (older.size < 2 || recent.size < 2) BleRange.Trend.STEADY else {
            val d = now - median(older.map { it.second })
            when { d >= 4 -> BleRange.Trend.CLOSER; d <= -4 -> BleRange.Trend.FARTHER; else -> BleRange.Trend.STEADY }
        }
        return BleRange.Estimate(now, trend, BleRange.oneMeter(txPower))
    }

    private fun median(v: List<Int>): Double = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2].toDouble() else (it[it.size / 2 - 1] + it[it.size / 2]) / 2.0 }
}
