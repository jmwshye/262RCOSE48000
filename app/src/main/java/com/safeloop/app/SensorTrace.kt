package com.safeloop.app

/**
 * 충격 앞뒤를 다시 볼 수 있게 센서 값을 잠깐 모아 둔다. 시각은 모두 센서 시각(elapsedRealtime 기준 ms)이다.
 * 안드로이드 코드가 없어 단위 테스트와 기록 재생에서 같은 값을 그대로 쓴다.
 */
class SensorTrace(private val keepMs: Long = 20_000) {
    /** 채널: L=감지에 쓴 선형 가속도 xyz(m/s²), A=중력 포함 가속도 xyz(m/s²), P=기압(hPa), X=근접(cm), B=밝기(lux), S=화면 켜짐(1/0) */
    data class Sample(val at: Long, val channel: Char, val x: Double, val y: Double = 0.0, val z: Double = 0.0)

    private val samples = ArrayDeque<Sample>()
    /** 근접·밝기·화면은 바뀔 때만 값이 온다. 오래전에 온 마지막 값도 지금 상태이므로 따로 남긴다. */
    private val dropped = HashMap<Char, Sample>()
    /** 근접 센서의 최대 거리. 이 값보다 작으면 무언가 가까이 있다. 센서가 없으면 null */
    var proximityMaxCm: Double? = null

    @Synchronized fun add(sample: Sample) {
        if (!sample.x.isFinite() || !sample.y.isFinite() || !sample.z.isFinite()) return
        samples.addLast(sample)
        val oldest = sample.at - keepMs
        while (samples.isNotEmpty() && samples.first().at < oldest) drop()
        // 센서가 몰려 와도 메모리를 넘지 않게 한다. 50Hz 두 채널 20초는 약 2,000개다.
        while (samples.size > 6_000) drop()
    }

    private fun drop() { val old = samples.removeFirst(); if (old.channel in STATE_CHANNELS) dropped[old.channel] = old }

    fun add(at: Long, channel: Char, x: Double, y: Double = 0.0, z: Double = 0.0) = add(Sample(at, channel, x, y, z))

    /** from..to 사이 값. 바뀔 때만 오는 채널은 from 시점의 상태를 앞에 붙인다. */
    @Synchronized fun window(from: Long, to: Long): List<Sample> {
        val states = STATE_CHANNELS.mapNotNull { stateAt(it, from - 1) }
        return states + samples.filter { it.at in from..to }
    }

    /** at 시점에 마지막으로 알려진 값 */
    @Synchronized fun stateAt(channel: Char, at: Long): Sample? =
        samples.lastOrNull { it.channel == channel && it.at <= at } ?: dropped[channel]?.takeIf { it.at <= at }

    @Synchronized fun clear() { samples.clear(); dropped.clear() }

    companion object {
        const val LINEAR = 'L'
        const val RAW = 'A'
        const val PRESSURE = 'P'
        const val PROXIMITY = 'X'
        const val LIGHT = 'B'
        const val SCREEN = 'S'
        val STATE_CHANNELS = setOf(PROXIMITY, LIGHT, SCREEN)
    }
}
