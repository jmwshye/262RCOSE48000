package com.safeloop.app

/**
 * 감지 시험 기록 파일(CSV)과 재생 평가. 안드로이드 코드가 없어 단위 테스트와 화면에서 같이 쓴다.
 * 시각은 충격 기준 상대 ms다. 절대 시각·위치·이름은 넣지 않는다.
 */
object TraceFile {
    const val HEADER = "# safeloop-trace v1"

    data class Trace(val meta: Map<String, String>, val samples: List<SensorTrace.Sample>) {
        val proximityMaxCm get() = meta["proximityMaxCm"]?.toDoubleOrNull()
        /** 기록할 때 앱이 감지했는지 */
        val detectedLive get() = meta["detected"] == "true"
    }

    /** samples의 시각은 센서 ms. impactAt을 0으로 맞춰 쓴다. */
    fun encode(meta: Map<String, String>, samples: List<SensorTrace.Sample>, impactAt: Long): String = buildString {
        appendLine(HEADER)
        meta.forEach { (key, value) -> appendLine("# $key=${value.replace('\n', ' ')}") }
        appendLine("t,ch,x,y,z")
        samples.forEach { s -> appendLine("${s.at - impactAt},${s.channel},${num(s.x)},${num(s.y)},${num(s.z)}") }
    }

    fun decode(text: String): Trace {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        require(lines.firstOrNull() == HEADER) { "감지 시험 기록 파일이 아니에요." }
        val meta = lines.filter { it.startsWith("# ") && it.contains('=') }.associate { it.removePrefix("# ").substringBefore('=') to it.substringAfter('=') }
        val samples = lines.filter { !it.startsWith("#") && it != "t,ch,x,y,z" }.mapNotNull { line ->
            val p = line.split(',')
            if (p.size < 5 || p[1].length != 1) null
            else SensorTrace.Sample(p[0].toLongOrNull() ?: return@mapNotNull null, p[1][0], p[2].toDoubleOrNull() ?: return@mapNotNull null, p[3].toDoubleOrNull() ?: 0.0, p[4].toDoubleOrNull() ?: 0.0)
        }
        return Trace(meta, samples)
    }

    private fun num(v: Double) = if (v == 0.0) "0" else "%.4f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.')
}

/** 시험 기록에 사람이 붙이는 정답. 넘어짐만 호출해야 하는 상황이다. */
enum class TraceSituation(val label: String, val shouldCall: Boolean) {
    FALL("넘어짐(매트)", true),
    PHONE_DROP("폰만 떨어뜨림", false),
    DAILY("일상 동작", false),
}

enum class TracePosition(val label: String) { PANTS("바지 주머니"), VEST("조끼 주머니"), HAND("손") }

object TraceReplay {
    private const val OFFSET = 1_000_000L
    data class Result(val detected: Boolean, val assessment: FallAssessment?)

    /** 기록된 선형 가속도를 지금의 감지기에 다시 넣고, 감지되면 v1 판정을 한다. 기준값을 바꾼 뒤 같은 기록으로 비교할 때 쓴다. */
    fun run(trace: TraceFile.Trace): Result {
        val detector = MotionDetector(enhancedRules = true)
        var detectedAt: Long? = null
        for (s in trace.samples) {
            // 기록 시각은 충격 기준이라 음수가 있다. 감지기는 실제 센서처럼 양수 시각을 받는다.
            when (s.channel) {
                SensorTrace.RAW -> detector.recordRaw(s.at + OFFSET, s.x, s.y, s.z)
                SensorTrace.LINEAR -> if (detector.sample(s.at + OFFSET, s.x, s.y, s.z)) {
                    detectedAt = s.at
                    break
                }
            }
        }
        val at = detectedAt ?: return Result(false, null)
        val features = FallAssessment.features(trace.samples, trace.proximityMaxCm, detector.lastImpactAt - OFFSET, at)
        return Result(true, FallAssessment.classify(features))
    }

    data class Summary(val falls: Int, val fallsCaught: Int, val others: Int, val othersCalled: Int, val unlabeled: Int, val byKind: Map<FallKind, Int>) {
        /** 놓친 넘어짐 수. 이 값이 늘어나는 기준 변경은 받아들이지 않는다. */
        val misses get() = falls - fallsCaught
        val text get() = "넘어짐 ${falls}건 중 ${fallsCaught}건 감지 · 놓침 ${misses}건\n넘어짐이 아닌 ${others}건 중 ${othersCalled}건 호출(오탐)" +
            (if (unlabeled > 0) "\n정답 없는 기록 ${unlabeled}건은 계산에서 뺐어요" else "")
    }

    fun summarize(results: List<Pair<TraceSituation?, Result>>): Summary {
        val labeled = results.filter { it.first != null }
        val falls = labeled.filter { it.first!!.shouldCall }
        val others = labeled.filter { !it.first!!.shouldCall }
        return Summary(falls.size, falls.count { it.second.detected }, others.size, others.count { it.second.detected },
            results.size - labeled.size, results.mapNotNull { it.second.assessment?.kind }.groupingBy { it }.eachCount())
    }
}
