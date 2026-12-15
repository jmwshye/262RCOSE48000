package com.safeloop.app

import java.io.File
import java.time.Instant
import java.util.zip.GZIPInputStream
import kotlin.math.sqrt

private data class GeoRow(val time: Long, val x: Double, val y: Double, val z: Double, val pressureHpa: Double?)

private fun replay(file: File, highRisk: Boolean) {
    var detector = MotionDetector(enhancedRules = true)
    var trace = SensorTrace()
    var started = 0
    var complete = 0
    var pressureWindows = 0
    var pressureClassifications = 0
    var alerts = 0
    var highAlerts = 0
    var maxG = 0.0
    var last: Long? = null
    var start = 0L
    var activeMs = 0L
    var pressureRows = 0
    var sampled = 0
    var previousBucket = -1L
    GZIPInputStream(file.inputStream()).bufferedReader().use { reader ->
        val names = reader.readLine().split(",")
        val hasPressure = "P(Pa)" in names
        for (line in reader.lineSequence()) {
            val fields = line.split(",")
            val time = Instant.parse(fields[0]).toEpochMilli()
            val GeoRow = GeoRow(time, fields[1].toDouble(), fields[2].toDouble(), fields[3].toDouble(),
                if (hasPressure) fields[names.indexOf("P(Pa)")].toFloatOrNull()?.toDouble() else null)
            val prior = last
            if (prior != null && time < prior) error("Nonmonotonic time in ${file.name}")
            if (prior == null || time - prior > 1000) {
                detector = MotionDetector(enhancedRules = true)
                trace = SensorTrace()
                previousBucket = -1L
                start = time
            } else {
                activeMs += time - prior
            }
            last = time
            GeoRow.pressureHpa?.let { pressure ->
                require(pressure in 800.0..1100.0) { "Unexpected pressure scale: $pressure" }
                trace.add(time, SensorTrace.PRESSURE, pressure)
                pressureRows++
            }
            val elapsed = time - start
            val bucket = elapsed / 20L
            if (elapsed < 2000 || bucket == previousBucket) continue
            previousBucket = bucket
            sampled++
            maxG = maxOf(maxG, sqrt(GeoRow.x * GeoRow.x + GeoRow.y * GeoRow.y + GeoRow.z * GeoRow.z) / 9.81)
            val priorImpact = detector.lastImpactAt
            val tracking = detector.tracking
            val alert = detector.sample(time, GeoRow.x, GeoRow.y, GeoRow.z)
            if (!tracking && detector.tracking) started++
            if (detector.lastImpactAt == priorImpact) continue
            complete++
            val impact = detector.lastImpactAt
            val features = FallAssessment.features(trace.window(impact - 12_000L, time), null, impact, time)
            if (features.pressureDropM != null) pressureWindows++
            val high = FallAssessment.classify(features.copy(near = true, lux = 0.0)).kind == FallKind.HEIGHT_DROP
            if (high) pressureClassifications++
            if (alert) alerts++
            if (high && alert) highAlerts++
        }
    }
    println(listOf(file.name.removeSuffix(".gz"), highRisk, activeMs, sampled, pressureRows, maxG, started, complete,
        pressureWindows, pressureClassifications, alerts, highAlerts).joinToString(","))
}

fun main(args: Array<String>) {
    println("file,high_risk,active_ms,accel_samples,pressure_rows,peak_g,started,completed,pressure_windows,pressure_height,alerts,joint_height_alerts")
    for (arg in args) replay(File(arg), false)
}

