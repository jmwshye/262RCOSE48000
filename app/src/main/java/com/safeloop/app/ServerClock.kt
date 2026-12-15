package com.safeloop.app

import kotlin.math.abs

/**
 * 서버 기한(본인 확인 15초, 동료 응답 30초)을 이 폰 시계로 셀 때 쓰는 시각 차이.
 * 폰 시계가 서버와 다르면 남은 시간이 처음부터 0초로 보이거나 너무 길게 보인다.
 * 서버 응답의 Date 헤더(초 단위)로 잰다. offsetMs = 서버 시각 - 폰 시각.
 */
object ServerClock {
    // Date 헤더는 초 단위라 2초보다 작은 차이는 보정하지 않는다(남은 초가 응답마다 흔들리지 않게).
    private const val MIN_SKEW_MS = 2_000L

    @Volatile var offsetMs = 0L
        private set

    fun record(serverDateMs: Long, receivedAtMs: Long) {
        if (serverDateMs <= 0L) return
        // 헤더는 초 아래를 버리므로 그 초의 가운데로 본다.
        val raw = serverDateMs + 500L - receivedAtMs
        offsetMs = if (abs(raw) < MIN_SKEW_MS) 0L else raw
    }

    /** 서버 시각을 이 폰 시계 기준으로 바꾼다. 0 이하는 "값 없음"이라 그대로 둔다. */
    fun toLocal(serverMs: Long): Long = if (serverMs <= 0L) serverMs else serverMs - offsetMs

    /** 이 폰 시각을 서버 시계 기준으로 바꾼다. */
    fun toServer(localMs: Long): Long = localMs + offsetMs

    internal fun reset() { offsetMs = 0L }
}

/**
 * 서버가 폰 시각을 엄격히 보는 값(기기 휴대 상태 observedAt: 10초 넘게 미래면 409 DEVICE_READING_STALE)에 쓴다.
 * 폰 시계가 서버보다 빨라도 거절되지 않게 서버 기준으로 바꿔 보낸다.
 */
fun serverInstantNow(): String = java.time.Instant.ofEpochMilli(ServerClock.toServer(System.currentTimeMillis())).toString()
