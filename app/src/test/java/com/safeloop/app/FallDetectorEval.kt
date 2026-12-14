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
        fun replay(samples: List<DoubleArray>, detector: MotionDetector = MotionDetector(enhancedRules = true)): String? {
            var next = Double.NEGATIVE_INFINITY
            var gravity: DoubleArray? = null
            for (s in samples) {
                if (s[0] < next) continue
                next = s[0] + 20.0 * 0.9
                val v = DoubleArray(3) { s[it + 1] * 9.80665 }
                val g = gravity?.also { for (i in 0..2) it[i] = 0.8 * it[i] + 0.2 * v[i] } ?: v.copyOf().also { gravity = it }
                val at = s[0].toLong() + 1_000_000
                detector.recordRaw(at, v[0], v[1], v[2])
                if (detector.sample(at, v[0] - g[0], v[1] - g[1], v[2] - g[2])) {
                    return detector.lastWindow?.substringAfter("reason=", "?") ?: "?"
                }
            }
            return null
        }

        fun pct(n: Int, d: Int) = if (d == 0) "-" else "%.1f%%".format(Locale.ROOT, 100.0 * n / d)
    }

    @Test fun umaFall() {
        val dir = System.getenv("SAFELOOP_UMAFALL")?.let(::File)
        assumeTrue("SAFELOOP_UMAFALL 폴더가 없어 건너뜀", dir != null && dir.isDirectory)
        val trials = dir!!.listFiles { f -> f.name.endsWith(".csv") }.orEmpty().sortedBy { it.name }
            .mapNotNull(::read).filter { it.phone.size > 50 }
        val hits = trials.associateWith { replay(it.phone) }
        val out = StringBuilder("# 공개 데이터 오프라인 재생(UMAFall 주머니 폰 50Hz) — 현장 성능 아님\n\n")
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
        out.appendLine("\n## 시도별\n")
        trials.forEach { out.appendLine("${it.name}\t${it.fall}\t${hits[it] ?: "-"}") }
        File("build/fall-eval.md").apply { parentFile.mkdirs() }.writeText(out.toString())
        println(out.lineSequence().take(40).joinToString("\n"))
    }
}
