package com.safeloop.app

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * 공개 데이터 오프라인 재생 평가(UMAFall, 오른쪽 바지 주머니 폰, 50Hz). 현장 성능이 아니다.
 * 데이터는 저장소에 넣지 않는다. 환경 변수 SAFELOOP_UMAFALL에 폴더를 주면 돌고, 없으면 건너뛴다.
 * 결과는 build/fall-eval.md 에 쓴다.
 */
class FallDetectorEval {
    class Trial(val name: String, val subject: Int, val fall: Boolean, val activity: String, val phone: List<DoubleArray>)

    companion object {
        private const val PHONE = 0

        fun read(file: File): Trial? {
            val m = Regex("""UMAFall_Subject_(\d+)_(ADL|Fall)_(.+?)_\d+_""").find(file.name) ?: return null
            val phone = ArrayList<DoubleArray>()
            file.forEachLine { line ->
                if (line.isEmpty() || !line[0].isDigit()) return@forEachLine
                val p = line.split(';')
                if (p.size < 7 || p[5].trim() != "0" || p[6].trim().toIntOrNull() != PHONE) return@forEachLine
                val v = doubleArrayOf(p[0].trim().toDoubleOrNull() ?: Double.NaN, p[2].trim().toDoubleOrNull() ?: Double.NaN,
                    p[3].trim().toDoubleOrNull() ?: Double.NaN, p[4].trim().toDoubleOrNull() ?: Double.NaN)
                if (v.all { it.isFinite() }) phone += v
            }
            return Trial(file.name, m.groupValues[1].toInt(), m.groupValues[2] == "Fall", m.groupValues[3], phone)
        }

        /** 앱이 원시 가속도만 있을 때처럼 0.8·0.2 저역 통과로 중력을 빼서 넣고, 원시 값도 함께 넣는다. 50Hz로 솎는다. */
        fun replay(samples: List<DoubleArray>, detector: MotionDetector = MotionDetector(enhancedRules = true)): String? =
            replayDetail(samples, detector).first

        /** (감지 사유 또는 null, 마지막 판단 창 설명, 선형 가속도 최댓값 G) */
        fun replayDetail(samples: List<DoubleArray>, detector: MotionDetector): Triple<String?, String?, Double> {
            var peak = 0.0
            var next = Double.NEGATIVE_INFINITY
            var gravity: DoubleArray? = null
            for (s in samples) {
                if (s[0] < next) continue
                next = s[0] + 20.0 * 0.9
                val v = DoubleArray(3) { s[it + 1] * 9.80665 }
                val g = gravity?.also { for (i in 0..2) it[i] = 0.8 * it[i] + 0.2 * v[i] } ?: v.copyOf().also { gravity = it }
                val at = s[0].toLong() + 1_000_000
                detector.recordRaw(at, v[0], v[1], v[2])
                val lin = DoubleArray(3) { v[it] - g[it] }
                peak = maxOf(peak, kotlin.math.sqrt(lin.sumOf { it * it }) / 9.80665)
                if (detector.sample(at, lin[0], lin[1], lin[2])) {
                    return Triple(detector.lastWindow?.substringAfter("reason=", "?") ?: "?", detector.lastWindow, peak)
                }
            }
            return Triple(null, detector.lastWindow, peak)
        }

        /** 비교할 규칙 묶음. 첫 줄은 12/15 기준(새 거르기 없음), 마지막 줄이 앱 기본값이다. */
        val VARIANTS = listOf(
            "12/15 기준" to MotionDetector.Rules(heldFilter = false),
            "F2 손에 듦 <2.0G" to MotionDetector.Rules(heldMaxG = 2.0),
            "F2 손에 듦 <3.0G" to MotionDetector.Rules(heldMaxG = 3.0),
            "F2 손에 듦 <3.5G" to MotionDetector.Rules(heldMaxG = 3.5),
            "앱 기본값" to MotionDetector.Rules(),
        )

        fun pct(n: Int, d: Int) = if (d == 0) "-" else "%.1f%%".format(Locale.ROOT, 100.0 * n / d)
    }

    @Test fun umaFall() {
        val dir = System.getenv("SAFELOOP_UMAFALL")?.let(::File)
        assumeTrue("SAFELOOP_UMAFALL 폴더가 없어 건너뜀", dir != null && dir.isDirectory)
        val trials = dir!!.listFiles { f -> f.name.endsWith(".csv") }.orEmpty().sortedBy { it.name }
            .mapNotNull(::read).filter { it.phone.size > 50 }
        val out = StringBuilder("# 공개 데이터 오프라인 재생(UMAFall 주머니 폰 50Hz) — 현장 성능 아님\n\n")
        out.appendLine("## 규칙 비교 (기준은 홀수 피험자로 정하고, 짝수는 확인에만 쓴다)\n")
        out.appendLine("| 규칙 | 홀수 넘어짐 | 홀수 오탐 | 짝수 넘어짐 | 짝수 오탐 |\n| --- | --- | --- | --- | --- |")
        val details = VARIANTS.map { (label, rules) ->
            val d = trials.associateWith { replayDetail(it.phone, MotionDetector(enhancedRules = true, rules = rules)) }
            fun cell(list: List<Trial>) = "${list.count { d[it]!!.first != null }}/${list.size}"
            val odd = trials.filter { it.subject % 2 == 1 }; val even = trials.filter { it.subject % 2 == 0 }
            out.appendLine("| $label | ${cell(odd.filter { it.fall })} | ${cell(odd.filter { !it.fall })} | " +
                "${cell(even.filter { it.fall })} | ${cell(even.filter { !it.fall })} |")
            d
        }
        val detail = details.last()
        val hits = detail.mapValues { it.value.first }
        out.appendLine("\n아래는 앱 기본값 결과다.\n")
        fun total(list: List<Trial>, label: String) {
            val f = list.filter { it.fall }; val a = list.filter { !it.fall }
            out.appendLine("$label: 넘어짐 ${f.count { hits[it] != null }}/${f.size} (${pct(f.count { hits[it] != null }, f.size)}) · " +
                "일상 오탐 ${a.count { hits[it] != null }}/${a.size} (${pct(a.count { hits[it] != null }, a.size)})")
        }
        total(trials, "전체")
        val subjects = trials.map { it.subject }.toSortedSet()
        total(trials.filter { it.subject % 2 == 1 }, "홀수 피험자(기준 정하기)")
        total(trials.filter { it.subject % 2 == 0 }, "짝수 피험자(확인)")
        out.appendLine("\n피험자 ${subjects.size}명\n\n| 동작 | 구분 | 감지/전체 | 사유 |\n| --- | --- | --- | --- |")
        trials.groupBy { it.activity to it.fall }.toSortedMap(compareBy({ !it.second }, { it.first })).forEach { (k, list) ->
            val reasons = list.mapNotNull { hits[it] }.groupingBy { it }.eachCount()
            out.appendLine("| ${k.first} | ${if (k.second) "넘어짐" else "일상"} | ${list.count { hits[it] != null }}/${list.size} | $reasons |")
        }
        out.appendLine("\n## 피험자 한 명씩 뺀 결과의 범위 (${subjects.size}가지)\n")
        val loso = subjects.map { s ->
            val rest = trials.filter { it.subject != s }
            val f = rest.filter { it.fall }; val a = rest.filter { !it.fall }
            100.0 * f.count { hits[it] != null } / f.size to 100.0 * a.count { hits[it] != null } / a.size
        }
        out.appendLine("넘어짐 %.1f~%.1f%% · 일상 오탐 %.1f~%.1f%%".format(Locale.ROOT,
            loso.minOf { it.first }, loso.maxOf { it.first }, loso.minOf { it.second }, loso.maxOf { it.second }))
        out.appendLine("\n## 틀린 시도의 판단 근거 (선형 최댓값 G · 마지막 판단 창)\n\n```")
        trials.filter { (hits[it] != null) != it.fall }.sortedBy { it.fall }.forEach {
            out.appendLine("${it.name.substringBefore("_20")}\t${if (it.fall) "놓침" else "오탐"}\t" +
                "%.1fG\t".format(Locale.ROOT, detail[it]!!.third) + (detail[it]!!.second ?: "-"))
        }
        out.appendLine("```\n\n## 시도별\n")
        trials.forEach { out.appendLine("${it.name}\t${it.fall}\t${hits[it] ?: "-"}") }
        File("build/fall-eval.md").apply { parentFile.mkdirs() }.writeText(out.toString())
        println(out.lineSequence().take(60).joinToString("\n"))
    }
}
