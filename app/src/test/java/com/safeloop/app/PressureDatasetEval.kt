package com.safeloop.app

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * 공개 데이터(iitis/floor-level-detection-data, 폰 기압 1초 간격)를 앱의 실제 계산(FloorEstimate, FallAssessment)에 넣어 본다.
 * 데이터는 라이선스 표시가 없어 저장소에 넣지 않는다. SAFELOOP_IITIS=<pressure_*.csv 폴더>일 때만 돈다.
 * 보고서: build/reports/public-datasets/iitis-pressure.md
 *
 * 사무실·쇼핑몰 건물에서 손에 든 폰 2종(2021년)의 기록이다. 공사 현장 성능이 아니다. 실제 넘어짐은 없다.
 */
class PressureDatasetEval {
    /** 층 높이를 모를 때 비교용으로만 쓰는 가정값. 앱은 이 값으로 층을 말하지 않는다(12/6 결정). */
    private val ASSUMED_FLOOR_M = 3.0

    data class Row(val at: Long, val device: String, val tag: String, val place: String, val hpa: Double)

    private val tagKo = mapOf(
        "Stoi" to "서 있음", "Idzie po schodach" to "계단", "Winda/schody ruchome" to "승강기·에스컬레이터",
        "Idzie powoli" to "천천히 걷기", "Idzie (ogolnie)" to "걷기", "Idzie normalnie" to "걷기", "Lezy" to "놓여 있음",
        "Siedzi (ogolnie)" to "앉음", "Siedzi (pufa/sofa)" to "앉음", "Siedzi (stoliki/hokery)" to "앉음", "Bieganie" to "뛰기",
    )

    private fun ko(tag: String) = tagKo[tag] ?: tag

    private fun read(f: File): List<Row> = f.readLines().drop(1).mapNotNull { line ->
        val c = line.split(';')
        if (c.size < 6) return@mapNotNull null
        val at = c[4].toLongOrNull() ?: return@mapNotNull null // "1.6166E+12"처럼 뭉개진 시각은 버린다
        val p = c[5].toDoubleOrNull() ?: return@mapNotNull null
        if (p !in 800.0..1100.0) null else Row(at, c[1], c[2], c[3], p)
    }.sortedBy { it.at }.distinctBy { it.at }

    private fun median(v: List<Double>): Double = v.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }
    private fun pct(v: List<Double>, q: Double): Double = v.sorted().let { if (it.isEmpty()) Double.NaN else it[((it.size - 1) * q).toInt()] }
    private fun f1(x: Double) = "%.1f".format(Locale.ROOT, x)
    private fun f2(x: Double) = "%.2f".format(Locale.ROOT, x)
    private fun share(n: Int, of: Int) = if (of == 0) "-" else "$n/$of (${"%.0f".format(Locale.ROOT, 100.0 * n / of)}%)"

    /** 같은 동작 표시가 이어진 구간. 2초 넘게 끊기면 나눈다. */
    private fun runs(rows: List<Row>): List<List<Row>> {
        val out = mutableListOf<MutableList<Row>>()
        for (r in rows) {
            val last = out.lastOrNull()?.last()
            if (last == null || last.tag != r.tag || last.place != r.place || r.at - last.at > 2_000) out += mutableListOf(r) else out.last() += r
        }
        return out
    }

    /** t 앞뒤 2초(5개 값) 중앙값. 앱은 충격 뒤 기압을 중앙값으로 읽는다. */
    private fun around(rows: List<Row>, t: Long) = median(rows.filter { abs(it.at - t) <= 2_000 }.map { it.hpa })

    @Test
    fun evaluate() {
        val dir = System.getenv("SAFELOOP_IITIS")?.let(::File)
        assumeTrue("SAFELOOP_IITIS가 없어 건너뜀", dir?.isDirectory == true)
        val files = dir!!.listFiles { f -> f.name.startsWith("pressure_") && f.name.endsWith(".csv") }!!.sortedBy { it.name }
        val data = files.associate { it.name to read(it) }
        fun file(part: String) = data.entries.firstOrNull { part in it.key }?.value.orEmpty()
        val md = StringBuilder()
        fun line(s: String = "") { md.appendLine(s) }

        line("# 공개 데이터 기압 재생 평가 (iitis floor-level-detection-data)")
        line()
        line("앱의 `FloorEstimate`, `FallAssessment` 계산에 공개 데이터 기압을 넣은 결과입니다. 건물 안에서 손에 든 폰 2종(2021년) 기록이며 공사 현장 성능이 아닙니다.")
        line()
        line("| 파일 | 기종 | 값 수 | 버린 줄 |")
        line("| --- | --- | --- | --- |")
        files.forEach { f ->
            val rows = data.getValue(f.name)
            line("| `${f.name.removePrefix("pressure_").removeSuffix(".csv")}` | ${rows.firstOrNull()?.device ?: "-"} | ${rows.size} | ${f.readLines().size - 1 - rows.size} |")
        }

        // 1. 기종 차이
        val sam = file("Samsung_podroze")
        val sony = file("Sony_podroze")
        val sonyAt = sony.associateBy { it.at }
        val pairs = sam.mapNotNull { s -> sonyAt[s.at]?.let { s to it } }
        val offset = median(pairs.map { it.second.hpa - it.first.hpa })
        line()
        line("## 1. 기종 차이 (같은 사람이 두 폰을 같이 들고 다님)")
        line()
        line("- 같은 시각 값 ${pairs.size}쌍. Sony − Samsung 중앙값 **${f2(offset)}hPa ≈ ${f1(offset * FloorEstimate.HPA_M)}m ≈ ${f1(offset * FloorEstimate.HPA_M / ASSUMED_FLOOR_M)}개 층(층 높이 3m로 볼 때)**.")
        line("- 기준값을 맞추지 않고 두 폰을 비교하면 이만큼 틀립니다. 같은 높이에서 기준값을 맞추는 이유입니다.")

        // 2. 기준값 맞춘 뒤 두 폰 비교. 두 폰은 늘 같은 높이라 정답은 0m.
        line()
        line("## 2. 기준값을 맞춘 뒤 두 폰 비교 (`FloorEstimate.aboveMe`, 정답 0m)")
        line()
        val firstStill = runs(sam).firstOrNull { it.first().tag == "Stoi" && it.size >= 20 }
        if (firstStill == null || pairs.isEmpty()) {
            line("- 기준값을 잡을 서 있는 구간이 없어 건너뜀.")
        } else {
            val t0 = firstStill.last().at
            val window = firstStill.map { it.at }.toSet()
            val samBase = FloorEstimate.Baseline(median(pairs.filter { it.first.at in window }.map { it.first.hpa }), t0)
            val sonyBase = FloorEstimate.Baseline(median(pairs.filter { it.first.at in window }.map { it.second.hpa }), t0)
            data class Check(val tag: String, val err: Double, val covered: Boolean, val label: String?)
            val checks = pairs.filter { it.first.at > t0 + 2_000 }.mapNotNull { (s, y) ->
                val h = FloorEstimate.aboveMe(sonyBase, around(sony, y.at), samBase, around(sam, s.at), s.at) ?: return@mapNotNull null
                Check(if (s.tag == y.tag) s.tag else "섞임", h.centerM, abs(h.centerM) <= h.errorM, FloorEstimate.diffLabel(h))
            }
            line("- 기준값: 처음 서 있던 ${firstStill.size}초의 중앙값. 그 뒤 ${checks.size}초를 5초 중앙값으로 비교.")
            line()
            line("| 구간 | 초 | 오차 중앙값 | 오차 95% | ±1.5m(반 층) 안 | 앱이 보인 범위 안에 정답 |")
            line("| --- | --- | --- | --- | --- | --- |")
            fun row(name: String, c: List<Check>) {
                val e = c.map { abs(it.err) }
                line("| $name | ${c.size} | ${f1(median(e))}m | ${f1(pct(e, 0.95))}m | ${share(e.count { it <= 1.5 }, e.size)} | ${share(c.count { it.covered }, c.size)} |")
            }
            row("전체", checks)
            checks.groupBy { it.tag }.toSortedMap().forEach { (tag, c) -> row(ko(tag), c) }
            line()
            val labels = checks.groupingBy { it.label ?: "층을 말하지 않음" }.eachCount().entries.sortedByDescending { it.value }
            line("동료 화면 문구: " + labels.joinToString(", ") { "${it.key} ${it.value}" })
            line()
            line("미리 정한 기준: 오차 95%가 ±1.5m 안 → **${if (pct(checks.map { abs(it.err) }, 0.95) <= 1.5) "통과" else "미달"}**.")
        }

        // 3. 한 폰으로 층 맞히기. 1층 → 4층 → 1층(계단, 층마다 멈춤)
        line()
        line("## 3. 한 폰으로 층 맞히기 (`aboveBaseline` + `floors`, 계단으로 한 층씩)")
        line()
        val walk = file("parter_3_parter")
        val stops = runs(walk).filter { it.first().tag == "Stoi" }
        val truth = listOf(1, 2, 3, 4, 3, 2, 1)
        if (stops.size != truth.size) {
            line("- 멈춘 구간이 ${stops.size}개라 순서(1→4→1층)와 맞지 않아 건너뜀.")
        } else {
            val base = FloorEstimate.Baseline(median(stops[0].map { it.hpa }), stops[0].last().at)
            val meds = stops.map { s -> median(s.map { it.hpa }) }
            val perFloor = meds.zipWithNext { a, b -> abs(a - b) }
            line("- 한 층 기압 차이: ${perFloor.joinToString(", ") { f2(it) }}hPa, 평균 ${f2(perFloor.average())}hPa ≈ **${f1(perFloor.average() * FloorEstimate.HPA_M)}m**(비교용 가정 층 높이 ${f1(ASSUMED_FLOOR_M)}m).")
            line()
            line("| 정답 | 높이 | 층 높이 3m로 본 범위 | 맞음 | 이 건물 층 높이로 본 범위 | 맞음 |")
            line("| --- | --- | --- | --- | --- | --- |")
            val realFloorM = perFloor.average() * FloorEstimate.HPA_M
            var hit3 = 0; var hitReal = 0
            stops.zip(truth).forEachIndexed { i, (s, f) ->
                val h = FloorEstimate.aboveBaseline(base, meds[i], s[s.size / 2].at)!!
                val r3 = FloorEstimate.floors(h, ASSUMED_FLOOR_M); val rr = FloorEstimate.floors(h, realFloorM)
                if (r3 != null && f in r3) hit3++
                if (rr != null && f in rr) hitReal++
                line("| ${f}층 | ${f1(h.centerM)}±${f1(h.errorM)}m | ${FloorEstimate.floorLabel(h, ASSUMED_FLOOR_M) ?: "말하지 않음"} | ${if (r3 != null && f in r3) "O" else "X"} | ${FloorEstimate.floorLabel(h, realFloorM) ?: "말하지 않음"} | ${if (rr != null && f in rr) "O" else "X"} |")
            }
            line()
            line("- 층 높이 3m: ${share(hit3, truth.size)}, 이 건물 층 높이: ${share(hitReal, truth.size)}. 층 높이를 동마다 정하는(W-8) 이유입니다.")
        }

        // 4. #30 규칙 재생. 넘어짐이 없는 기록이므로, 사람이 아래로 떨어졌다고 쓰면 모두 잘못된 주장이다.
        line()
        line("## 4. 충격 판정의 기압 높이 규칙 (PR #30) 재생")
        line()
        line("넘어짐이 없는 기록의 매 초를 충격 순간이라고 가정하고(판정은 3초 뒤), 폰이 주머니 속이고 충격 직전 자유낙하도 그 기압 높이에 맞을 만큼 있었다고 두었습니다(가장 불리한 경우). 실제 승강기·계단 이동은 자유낙하가 없거나 높이에 비해 짧아 12/6 규칙(기압 높이에 맞는 자유낙하가 있을 때만 기압 높이를 씀)으로 빠집니다. 아래 표는 그 규칙을 통과했다고 쳤을 때 기압 모양만으로 거르는 정도입니다. 사람이 2m 넘게 떨어졌다고 쓰면 모두 잘못된 주장입니다. 실제 넘어짐을 놓치지 않는지는 이 데이터로 볼 수 없습니다(단위 테스트로만 확인).")
        line()
        data class Claim(val tag: String, val naive: Boolean, val pr30: Boolean, val rule: Boolean, val after: Boolean)
        // 기압 높이를 사람이 떨어진 높이로 썼는지. 자유낙하만으로 떨어졌다고 본 경우(몸 자유낙하 0.6초 이상)는 빼고 기압 규칙만 본다.
        fun personDrop(a: FallAssessment) = a.kind == FallKind.HEIGHT_DROP && a.dropRangeM != null &&
            (a.features.pressureDropM ?: 0.0) >= FallAssessment.HEIGHT_DROP_M && a.reasons.none { "기압 높이는 쓰지 않음" in it || "기압 높이를 사람의" in it }
        val claims = data.values.flatMap { rows ->
            rows.filter { it.at - rows.first().at >= 12_000 && rows.last().at - it.at >= 3_000 }.mapNotNull { r ->
                val samples = rows.filter { it.at in r.at - 12_000..r.at + 3_000 }.map { SensorTrace.Sample(it.at, SensorTrace.PRESSURE, it.hpa) }
                val raw = FallAssessment.features(samples, null, r.at, r.at + 3_000)
                val drop = raw.pressureDropM ?: return@mapNotNull null
                val f = raw.copy(near = true, lux = 0.0, freeFallMs = FallAssessment.neededFreeFallMs(drop))
                val a = FallAssessment.classify(f)
                // #30 규칙 = 충격 뒤 움직임을 보지 않던 판정
                val old = FallAssessment.classify(f.copy(pressureAfterMovingM = null))
                Claim(r.tag, drop >= FallAssessment.HEIGHT_DROP_M, personDrop(old), personDrop(a), a.reasons.any { "충격 뒤에도" in it || "천천히 계속" in it })
            }
        }
        line("| 동작 | 시점 | 기압만 봄(2m 이상 아래) | #30 규칙 | 충격 뒤 움직임까지 봄 | 충격 뒤 움직여 뺌 |")
        line("| --- | --- | --- | --- | --- | --- |")
        claims.groupBy { ko(it.tag) }.toSortedMap().forEach { (tag, c) ->
            line("| $tag | ${c.size} | ${share(c.count { it.naive }, c.size)} | ${share(c.count { it.pr30 }, c.size)} | ${share(c.count { it.rule }, c.size)} | ${c.count { it.after }} |")
        }
        line("| 전체 | ${claims.size} | ${share(claims.count { it.naive }, claims.size)} | ${share(claims.count { it.pr30 }, claims.size)} | ${share(claims.count { it.rule }, claims.size)} | ${claims.count { it.after }} |")
        line()
        line("- 1초 간격 기록이라 앱(더 촘촘히 읽음)보다 중앙값에 쓰는 값이 적습니다. 충격 뒤 구간(1~3초)은 값이 2~3개뿐이라 앱보다 흔들림에 민감합니다.")
        line("- 판정 문구만 바뀝니다. 호출 여부는 바뀌지 않습니다(12/2 결정).")

        // 5. 한 폰이 가만히 있을 때 흐르는 양 (날씨 + 기압계)
        line()
        line("## 5. 가만히 놓인 폰의 기압 흐름 (`aboveBaseline` 오차 가정 확인)")
        line()
        line("| 파일 | 구간 | 길이 | 처음→끝 변화 | 시간당 흐름 | 흔들림(이웃 값 차이 중앙값) |")
        line("| --- | --- | --- | --- | --- | --- |")
        data.forEach { (name, rows) ->
            runs(rows).filter { it.first().tag == "Lezy" && it.last().at - it.first().at >= 3 * 60_000 }.forEach { r ->
                val hours = (r.last().at - r.first().at) / 3_600_000.0
                val start = median(r.take(60).map { it.hpa }); val end = median(r.takeLast(60).map { it.hpa })
                val noise = median(r.zipWithNext { a, b -> abs(b.hpa - a.hpa) }) * FloorEstimate.HPA_M
                line("| `${name.removePrefix("pressure_").removeSuffix(".csv")}` | ${ko(r.first().tag)}·${r.first().place} | ${f1(hours * 60)}분 | ${f1((start - end) * FloorEstimate.HPA_M)}m | ${f1(abs(start - end) * FloorEstimate.HPA_M / hours)}m/시간 | ${f2(noise)}m |")
            }
        }
        line()
        line("- 앱 가정: 한 폰은 기준값 뒤 시간당 ${f1(FloorEstimate.WEATHER_M_PER_H + FloorEstimate.DRIFT_M_PER_H)}m씩 범위가 넓어짐. 하루 몇 시간의 기록이라 날씨가 크게 바뀌는 날은 들어 있지 않을 수 있습니다(기상청 자료로 따로 확인).")

        val out = File("build/reports/public-datasets").apply { mkdirs() }.resolve("iitis-pressure.md")
        out.writeText(md.toString())
        println(md)
        println("보고서: ${out.absolutePath}")
    }
}
