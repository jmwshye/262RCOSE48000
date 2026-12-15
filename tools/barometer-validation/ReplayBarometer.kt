package com.safeloop.app

import java.io.File
import kotlin.math.sqrt

private fun replay(file: File, highRisk: Boolean, hasNativeLinear: Boolean) {
    val detector = MotionDetector(enhancedRules = true)
    val trace = SensorTrace()
    var startedAt: Long? = null
    var lastAt = 0L
    var rawCount = 0
    var pressureCount = 0
    var linearCount = 0
    var minPressure = Double.POSITIVE_INFINITY
    var maxPressure = Double.NEGATIVE_INFINITY
    var maxG = 0.0
    var windows = 0
    var detections = 0
    var heightDrops = 0
    var heightDropsAtDetection = 0
    var windowsWithPressure = 0
    var maximumDrop: Double? = null
    val gravity = DoubleArray(3)
    file.useLines { lines ->
        for (row in lines.drop(1)) {
            val fields = row.split(',')
            val at = fields[0].toLong()
            val channel = fields[1].single()
            val x = fields[2].toDouble()
            val y = fields[3].toDouble()
            val z = fields[4].toDouble()
            val start = startedAt ?: at.also { startedAt = it }
            check(at >= lastAt) { "Out-of-order sample in ${file.name}" }
            lastAt = at
            when (channel) {
                SensorTrace.PRESSURE -> {
                    pressureCount++
                    minPressure = minOf(minPressure, x)
                    maxPressure = maxOf(maxPressure, x)
                }
                SensorTrace.RAW -> {
                    rawCount++
                    detector.recordRaw(at, x, y, z)
                }
            }
            trace.add(at, channel, x, y, z)
            if (channel != (if (hasNativeLinear) SensorTrace.LINEAR else SensorTrace.RAW)) continue
            val linear = doubleArrayOf(x, y, z)
            if (!hasNativeLinear) {
                for (axis in linear.indices) {
                    gravity[axis] = 0.8 * gravity[axis] + 0.2 * linear[axis]
                    linear[axis] -= gravity[axis]
                }
            }
            if (at - start < 2_000) continue
            if (!hasNativeLinear) trace.add(at, SensorTrace.LINEAR, linear[0], linear[1], linear[2])
            linearCount++
            maxG = maxOf(maxG, sqrt(linear.sumOf { it * it }) / 9.81)
            val priorImpact = detector.lastImpactAt
            val detected = detector.sample(at, linear[0], linear[1], linear[2])
            if (detector.lastImpactAt == priorImpact) continue
            val assessment = FallAssessment.of(trace, detector.lastImpactAt, at)
            val drop = assessment.features.pressureDropM
            if (drop != null) {
                windowsWithPressure++
                maximumDrop = maxOf(maximumDrop ?: drop, drop)
            }
            val height = assessment.kind == FallKind.HEIGHT_DROP
            windows++
            if (detected) detections++
            if (height) heightDrops++
            if (height && detected) heightDropsAtDetection++
            println(listOf("window", file.nameWithoutExtension, highRisk, detector.lastImpactAt - start,
                at - start, detected, drop, assessment.kind, detector.lastWindow).joinToString(","))
        }
    }
    check(rawCount > 0 && linearCount > 0) { "Missing acceleration in ${file.name}" }
    val pressureSpan = if (pressureCount > 0) (maxPressure - minPressure) * 8.3 else null
    println(listOf("summary", file.nameWithoutExtension, highRisk, lastAt - checkNotNull(startedAt),
        rawCount, pressureCount, linearCount, hasNativeLinear, maxG, windows, windowsWithPressure, detections,
        heightDrops, heightDropsAtDetection, maximumDrop, pressureSpan, detector.tracking).joinToString(","))
}

fun main(args: Array<String>) {
    require(args.isNotEmpty()) { "Usage: ReplayBarometerKt <NIST sensor CSV>..." }
    println("window,file,high_risk,impact_ms,end_ms,detected,pressure_drop_m,assessment,detector_window")
    println("summary,file,high_risk,duration_ms,raw_samples,pressure_samples,linear_samples,native_linear,max_linear_g,windows,windows_with_pressure,detections,height_drops,height_drops_at_detection,max_candidate_drop_m,pressure_span_m,pending_at_end")
    for (name in args) {
        val file = File(name)
        val hasNativeLinear = file.useLines { lines -> lines.drop(1).any { it.substringAfter(',').startsWith("L,") } }
        replay(file, highRisk = false, hasNativeLinear)
    }
}
