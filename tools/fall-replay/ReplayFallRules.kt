package com.safeloop.app

import java.io.File
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.zip.ZipFile

private data class Sample(val at: Long, val axes: DoubleArray)

private fun replay(id: String, samples: List<Sample>) {
    val legacy = MotionDetector()
    val enhanced = MotionDetector(enhancedRules = true)
    val gravity = samples.firstOrNull()?.axes?.copyOf() ?: return
    var last = Long.MIN_VALUE
    var legacyAlert = false
    var enhancedAlert = false
    var reason = ""
    for ((time, axes) in samples) {
        if (time <= last) continue
        last = time
        val at = time + 1
        enhanced.recordRaw(at, axes[0], axes[1], axes[2])
        val linear = DoubleArray(3) { axis ->
            gravity[axis] = 0.8 * gravity[axis] + 0.2 * axes[axis]
            axes[axis] - gravity[axis]
        }
        if (legacy.sample(at, linear[0], linear[1], linear[2])) legacyAlert = true
        if (enhanced.sample(at, linear[0], linear[1], linear[2]) && !enhancedAlert) {
            enhancedAlert = true
            reason = enhanced.lastWindow.orEmpty().substringAfter("reason=", "")
        }
    }
    println("$id,$legacyAlert,$enhancedAlert,$reason")
}

private fun smartFall(root: File) {
    val filename = Regex("""S(\d+)A(\d+)T(\d+)\.csv""")
    val dottedClock = Regex("""^(\d{2})\.(\d{2}:\d{2}\.\d+)$""")
    for (group in listOf("young", "old")) {
        val phone = root.resolve("$group/accelerometer/phone")
        require(phone.isDirectory)
        for (file in phone.walkTopDown().filter { it.isFile && it.extension == "csv" }.sortedBy { it.name }) {
            val (subject, activity, trial) = requireNotNull(filename.matchEntire(file.name)).destructured
            var previous: LocalDateTime? = null
            var origin: LocalDateTime? = null
            val samples = runCatching {
                file.useLines { lines ->
                    lines.mapNotNull { line ->
                        val values = line.trim().removePrefix("\uFEFF").split(',').map(String::trim)
                        if (values.all(String::isEmpty)) return@mapNotNull null
                        require(values.size == 4)
                        val clock = values[0]
                        val time = if (' ' in clock || 'T' in clock) {
                            LocalDateTime.parse(clock.replace(' ', 'T'))
                        } else {
                            val local = LocalTime.parse(clock.replace(dottedClock, "$1:$2"))
                            val date = previous?.toLocalDate() ?: LocalDate.of(2000, 1, 1)
                            val candidate = date.atTime(local)
                            if (previous?.let { Duration.between(candidate, it).toHours() >= 12 } == true)
                                candidate.plusDays(1) else candidate
                        }
                        previous = time
                        if (origin == null) origin = time
                        val axes = DoubleArray(3) { values[it + 1].toDouble() }
                        require(axes.all(Double::isFinite))
                        Sample(Duration.between(origin, time).toMillis(), axes)
                    }.toList()
                }
            }.onFailure {
                System.err.println("${file.name}: ${it.message}")
            }.getOrNull() ?: continue
            replay("$group,$subject,$activity,$trial", samples)
        }
    }
}

private fun umaFall(archive: File) {
    val filename = Regex("""UMAFall_Subject_(\d+)_(ADL|FALL)_(.+)_(\d+)_\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}\.csv""",
        RegexOption.IGNORE_CASE)
    val trials = mutableMapOf<Pair<String, String>, Int>()
    ZipFile(archive).use { zip ->
        for (entry in zip.entries().asSequence().filter { it.name.endsWith(".csv", ignoreCase = true) }.sortedBy { it.name }) {
            val (subject, kind) = requireNotNull(filename.matchEntire(entry.name.substringAfterLast('/'))).destructured
            val activity = if (kind.equals("fall", ignoreCase = true)) "10" else "01"
            val pair = subject to activity
            val trial = trials.getOrDefault(pair, 0) + 1
            trials[pair] = trial
            var origin: Int? = null
            val samples = zip.getInputStream(entry).bufferedReader().useLines { lines ->
                lines.filter { it.firstOrNull()?.isDigit() == true }.mapNotNull { line ->
                    val values = line.trim().split(';')
                    if (values[5] != "0" || values[6] != "0") return@mapNotNull null
                    val index = values[1].toInt()
                    if (origin == null) origin = index
                    val offset = index - checkNotNull(origin)
                    if (offset % 4 != 0) return@mapNotNull null
                    Sample(offset * 5L, DoubleArray(3) { values[it + 2].toDouble() * 9.81 })
                }.toList()
            }
            replay("umafall,$subject,$activity,${trial.toString().padStart(2, '0')}", samples)
        }
    }
}

fun main(args: Array<String>) {
    require(args.size == 2) { "Usage: <smartfallmm|umafall> <dataset-root-or-zip>" }
    println("group,subject,activity,trial,original,enhanced,reason")
    val file = File(args[1])
    when (args[0]) {
        "smartfallmm" -> smartFall(file)
        "umafall" -> umaFall(file)
        else -> error("Unknown dataset: ${args[0]}")
    }
}
