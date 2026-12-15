package com.safeloop.app

import android.content.Context
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 감지 시험 기록(개발용 빌드에서만). 3G 넘는 충격마다 앞 10초·뒤 관찰 구간의 센서 값을 이 폰에만 남긴다.
 * 서버로 보내지 않는다. 정답(상황·휴대 위치)은 사람이 붙이고, 기록 파일은 고치지 않고 정답 파일에 덧붙인다.
 */
object TraceStore {
    private const val LABELS = "labels.csv"
    private val NAME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")

    data class Entry(val name: String, val detectedLive: Boolean, val kind: FallKind?, val situation: TraceSituation?, val position: TracePosition?, val savedAt: Long = 0)

    fun enabled(context: Context) = BuildConfig.DEBUG && prefs(context).getBoolean("traceRecording", false)
    fun setEnabled(context: Context, on: Boolean) { if (BuildConfig.DEBUG) prefs(context).edit().putBoolean("traceRecording", on).apply() }

    private fun prefs(context: Context) = context.getSharedPreferences("safeloop", Context.MODE_PRIVATE)
    private fun dir(context: Context) = File(context.filesDir, "traces").apply { mkdirs() }

    /** 목록에 보일 저장 시각. 파일 이름이 아니라 저장한 순간을 한국 시각으로 보인다. 예전 이름이 UTC여도 맞게 보인다(U31). */
    fun clock(savedAt: Long): String = java.time.Instant.ofEpochMilli(savedAt).atZone(koreaZone).format(DateTimeFormatter.ofPattern("MM/dd HH:mm:ss"))

    @Synchronized fun save(context: Context, text: String): String {
        // 폰 기본 시간대(에뮬레이터는 UTC)가 아니라 한국 시각으로 이름을 짓는다(U31).
        val name = "trace-${LocalDateTime.now(koreaZone).format(NAME)}.csv"
        File(dir(context), name).writeText(text)
        return name
    }

    @Synchronized fun list(context: Context): List<Entry> {
        val labels = labels(context)
        return dir(context).listFiles { f -> f.name.startsWith("trace-") && f.name.endsWith(".csv") }.orEmpty().sortedByDescending { it.name }.map { file ->
            val meta = file.useLines { lines -> lines.takeWhile { it.startsWith("#") }.filter { it.contains('=') }.associate { it.removePrefix("# ").substringBefore('=') to it.substringAfter('=') } }
            val label = labels[file.name]
            Entry(file.name, meta["detected"] == "true", meta["kind"]?.let { runCatching { FallKind.valueOf(it) }.getOrNull() }, label?.first, label?.second, file.lastModified())
        }
    }

    /** 정답을 덧붙인다. 같은 기록에 다시 붙이면 마지막 줄이 쓰인다. */
    @Synchronized fun label(context: Context, name: String, situation: TraceSituation, position: TracePosition) {
        File(dir(context), LABELS).appendText("$name,${situation.name},${position.name},${System.currentTimeMillis()}\n")
    }

    private fun labels(context: Context): Map<String, Pair<TraceSituation, TracePosition>> {
        val file = File(dir(context), LABELS)
        if (!file.exists()) return emptyMap()
        return file.readLines().mapNotNull { line ->
            val p = line.split(',')
            val situation = p.getOrNull(1)?.let { runCatching { TraceSituation.valueOf(it) }.getOrNull() }
            val position = p.getOrNull(2)?.let { runCatching { TracePosition.valueOf(it) }.getOrNull() }
            if (situation == null || position == null) null else p[0] to (situation to position)
        }.toMap()
    }

    /** 지금 감지 기준으로 모든 기록을 다시 돌려 본 결과 */
    @Synchronized fun evaluate(context: Context): TraceReplay.Summary {
        val labels = labels(context)
        val results = dir(context).listFiles { f -> f.name.startsWith("trace-") && f.name.endsWith(".csv") }.orEmpty().mapNotNull { file ->
            runCatching { labels[file.name]?.first to TraceReplay.run(TraceFile.decode(file.readText())) }.getOrNull()
        }
        return TraceReplay.summarize(results)
    }

    /** 기록 전체를 zip 하나로 묶는다. 공유 화면으로 넘겨 PC에서 분석한다. */
    @Synchronized fun export(context: Context): File {
        val out = File(File(context.cacheDir, "exports").apply { mkdirs() }, "safeloop-traces.zip")
        ZipOutputStream(out.outputStream()).use { zip ->
            dir(context).listFiles().orEmpty().filter { it.isFile }.forEach { file ->
                zip.putNextEntry(ZipEntry(file.name)); file.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            }
        }
        return out
    }

    @Synchronized fun clear(context: Context) { dir(context).listFiles().orEmpty().forEach { it.delete() } }
}
