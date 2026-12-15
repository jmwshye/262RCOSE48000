package com.safeloop.app

import java.io.File
import java.time.Duration
import java.time.LocalDateTime
import kotlin.math.hypot

private data class Row(val at: Long, val fields: List<String>)

private fun read(file: File, fieldCount: Int, start: LocalDateTime): List<Row> =
    file.useLines { lines -> lines.map { line ->
        val fields = line.split(',')
        require(fields.size == fieldCount) { "Unexpected field count in ${file.name}" }
        val time = LocalDateTime.parse("2025-" + fields[1].trim().replace(' ', 'T'))
        Row(Duration.between(start, time).toMillis(), fields)
    }.toList() }.also { rows ->
        require(rows.zipWithNext().all { (a, b) -> b.at > a.at && b.fields[0].toLong() == a.fields[0].toLong() + 1 })
    }

private fun acceleration(row: Row): SensorTrace.Sample {
    // Decimal part is in millionths of m/s² in the original files.
    fun axis(i: Int) = (row.fields[i].toInt() + row.fields[i + 1].toInt() / 1_000_000.0).toFloat().toDouble()
    return SensorTrace.Sample(row.at, SensorTrace.RAW, axis(2), axis(4), axis(6))
}

private fun replay(acc: List<SensorTrace.Sample>, pressure: List<SensorTrace.Sample>, periodMs: Int, highRisk: Boolean, onBody: Boolean) {
    val trace = SensorTrace()
    if (onBody) {
        // Model a phone kept in a pocket throughout the recording. These are assumed states.
        trace.proximityMaxCm = 5.0
        trace.add(0, SensorTrace.PROXIMITY, 0.0)
        trace.add(0, SensorTrace.LIGHT, 0.0)
    }
    val detector = MotionDetector(enhancedRules = true)
    val gravity = DoubleArray(3)
    val raw = if (periodMs == 0) acc else acc.distinctBy { it.at / periodMs }
    var pressureIndex = 0
    var opened = 0
    var closed = 0
    var suspected = 0
    var pressureAvailable = 0
    var acceptedPressure = 0
    var acceptedPressureOnAlert = 0
    var heightDrop = 0
    var heightDropOnAlert = 0
    for (sample in raw) {
        while (pressureIndex < pressure.size && pressure[pressureIndex].at <= sample.at) {
            trace.add(pressure[pressureIndex++])
        }
        trace.add(sample)
        detector.recordRaw(sample.at, sample.x, sample.y, sample.z)
        val v = doubleArrayOf(sample.x, sample.y, sample.z)
        for (i in v.indices) {
            gravity[i] = 0.8 * gravity[i] + 0.2 * v[i]
            v[i] -= gravity[i]
        }
        if (sample.at < 2_000) continue
        trace.add(sample.at, SensorTrace.LINEAR, v[0], v[1], v[2])
        val wasTracking = detector.tracking
        val prev = detector.lastImpactAt
        val alerted = detector.sample(sample.at, v[0], v[1], v[2])
        if (!wasTracking && detector.tracking) opened++
        if (detector.lastImpactAt == prev) continue

        val assessment = FallAssessment.of(trace, detector.lastImpactAt, sample.at)
        val f = assessment.features
        check(!onBody || f.inPocket == true) { "Assumed pocket state missing at ${detector.lastImpactAt}" }
        // Reuse the app classifier with carry state withheld to isolate its pressure evidence.
        val pressureAccepted = if (onBody) FallAssessment.classify(f.copy(near = null)).phoneOnly else assessment.phoneOnly
        val isHeightDrop = assessment.kind == FallKind.HEIGHT_DROP
        closed++
        if (alerted) suspected++
        if (f.pressureDropM != null) pressureAvailable++
        if (pressureAccepted) {
            acceptedPressure++
            if (alerted) acceptedPressureOnAlert++
        }
        if (isHeightDrop) {
            heightDrop++
            if (alerted) heightDropOnAlert++
        }
        val window = listOf("window", periodMs, highRisk, detector.lastImpactAt, sample.at, alerted,
            f.pressureDropM, f.pressureNoiseM, f.pressureMovingM, f.freeFallMs, assessment.phoneOnly,
            assessment.kind, detector.lastWindow)
        println((if (onBody) window + pressureAccepted else window).joinToString(",") { it?.toString().orEmpty() })
    }
    val summary = listOf(periodMs, highRisk, raw.size, opened, closed, suspected, pressureAvailable,
        acceptedPressure, acceptedPressureOnAlert, heightDrop, detector.tracking)
    System.err.println((if (onBody) summary + heightDropOnAlert else summary).joinToString(","))
}

fun main(args: Array<String>) {
    require(args.size == 2 || (args.size == 3 && args[2] == "--on-body")) {
        "Usage: ReplayFfhKt <ACC.txt> <ENV.txt> [--on-body]"
    }
    val onBody = args.size == 3
    val start = LocalDateTime.of(2025, 1, 21, 2, 0)
    val acc = read(File(args[0]), 8, start).map(::acceleration)
    val pressure = read(File(args[1]), 11, start).map { row ->
        SensorTrace.Sample(row.at, SensorTrace.PRESSURE, (row.fields[5].toInt() / 100.0).toFloat().toDouble())
    }
    require(acc.first().at in 0..100 && pressure.first().at == 0L)
    require(hypot(hypot(acc.first().x, acc.first().y), acc.first().z) in 8.0..12.0)
    val windowHeader = "record,accel_period_ms,high_risk,impact_ms,end_ms,motion_detected,pressure_drop_m,pressure_noise_m,pressure_moving_m,free_fall_ms,phone_only,assessment,window"
    val summaryHeader = "accel_period_ms,high_risk,accel_samples,impact_windows_started,impact_windows_completed,motion_detected,pressure_computable,pressure_accepted,pressure_accepted_with_motion,person_height_drop,pending"
    println(if (onBody) "$windowHeader,pressure_accepted" else windowHeader)
    System.err.println(if (onBody) "$summaryHeader,height_drop_with_motion" else summaryHeader)
    for (period in listOf(0, 20)) {
        replay(acc, pressure, period, false, onBody)
    }
}
