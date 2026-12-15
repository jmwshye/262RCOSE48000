package com.safeloop.app

// "지금 하는 작업 말하기"의 판단 규칙. AI 학습 없이 정해진 단어 목록으로만 판단한다.
// 말한 내용은 폰 밖으로 보내지 않는다. 기기와 서버 없이 시험할 수 있게 순수 함수로 둔다.

/** 녹음을 폰에 두는 기간. 지나면 지운다. 현장 사진과 같다. 법률 검토 전 가정값. */
const val TASK_VOICE_KEEP_DAYS = 30
/** 한 번에 녹음하는 최대 길이 */
const val TASK_VOICE_MAX_MS = 20_000L
/** 고위험 작업을 시작하고 이만큼 지나면 "끝나셨나요?"를 묻는다. 정해지지 않은 가정값. */
const val HIGH_RISK_CHECK_MS = 60 * 60_000L
/** "아직 하는 중"이라고 답하면 이만큼 뒤에 다시 묻는다. 정해지지 않은 가정값. */
const val HIGH_RISK_RECHECK_MS = 30 * 60_000L

/** 서버가 받는 고위험 작업 4가지와, 그 작업을 가리키는 현장 말. 붙여 쓰거나 띄어 쓴 말을 모두 찾도록 띄어쓰기를 지운 뒤 비교한다. */
private val TASK_WORDS = linkedMapOf(
    "aerial_lift" to listOf("고소작업대", "고소작업차", "스카이차", "스카이", "렌탈", "시저", "리프트차", "차량탑재"),
    "opening" to listOf("개구부", "오프닝", "단부", "슬래브끝", "피트", "엘리베이터피트", "구멍옆", "뚫린곳"),
    "ladder" to listOf("사다리", "사닥다리", "접사다리", "a형사다리"),
    "scaffold" to listOf("비계", "아시바", "족장", "작업발판", "발판위", "달비계", "말비계"),
)

/** 4가지에 딱 맞지 않아도 높은 곳이나 추락 위험을 말하는 단어. 종류는 작업자가 고른다. */
private val HIGH_PLACE_WORDS = listOf("지붕", "고소", "높은곳", "높은데", "외벽", "로프", "안전대", "안전고리걸", "난간밖", "옥상끝", "철골위", "빔위")

// "안 해요" 같은 부정은 일부러 읽지 않는다. "사다리 위인데 안전대가 없어"를 일반 작업으로 잘못 넘기면 위험하다.
// 대신 고위험으로 보이면 항상 작업자에게 "맞아요?"를 묻고, 아니라고 하면 일반 작업으로 바꾼다.

sealed interface TaskGuess {
    /** 4가지 중 하나로 보인다. 작업자에게 "맞아요?"를 묻는다. */
    data class Known(val task: String) : TaskGuess
    /** 높은 곳 작업 같지만 종류는 모른다. 작업자가 4가지 중에 고른다. */
    data object HighPlace : TaskGuess
    /** 고위험 단어가 없다. 일반 작업으로 기록하되, 작업자가 바꿀 수 있다. */
    data object Ordinary : TaskGuess
}

private fun compact(text: String) = text.lowercase().replace(Regex("[\\s·.,!?~]"), "")

/** 작업 설명 한 문장(또는 인식 후보 여러 개)에서 고위험 작업 종류를 고른다. */
fun guessTask(candidates: List<String>): TaskGuess {
    val texts = candidates.map(::compact).filter { it.isNotBlank() }
    if (texts.isEmpty()) return TaskGuess.Ordinary
    for (text in texts) TASK_WORDS.entries.firstOrNull { (_, words) -> words.any { it in text } }?.let { return TaskGuess.Known(it.key) }
    if (texts.any { text -> HIGH_PLACE_WORDS.any { it in text } }) return TaskGuess.HighPlace
    return TaskGuess.Ordinary
}

enum class EndAnswer { ENDED, CONTINUING, UNKNOWN }

private val CONTINUING_WORDS = listOf("아직", "계속", "하는중", "하고있", "진행중", "안끝", "덜끝", "조금더", "좀더", "아니")
private val ENDED_WORDS = listOf("끝났", "끝냈", "끝남", "끝", "완료", "마쳤", "마침", "다했", "내려왔", "종료")
/** 짧은 대답은 그 말만 했을 때만 "끝났다"로 본다. "예정", "어제" 같은 말을 대답으로 읽지 않게 한다. */
private val SHORT_YES = setOf("네", "네네", "넵", "예", "응", "응응", "yes")

/** "고위험 작업 끝나셨나요?"에 대한 말이나 글 답을 읽는다. "안 끝났어"처럼 끝이 들어간 부정을 먼저 본다. 애매하면 UNKNOWN으로 다시 묻는다. */
fun readEndAnswer(candidates: List<String>): EndAnswer {
    for (raw in candidates) {
        val text = compact(raw)
        if (text.isBlank()) continue
        if (CONTINUING_WORDS.any { it in text }) return EndAnswer.CONTINUING
        if (text in SHORT_YES || ENDED_WORDS.any { it in text }) return EndAnswer.ENDED
    }
    return EndAnswer.UNKNOWN
}

/** 다음에 "끝나셨나요?"를 물을 시각. 고위험 작업 중이 아니면 null */
fun highRiskCheckDue(startedAt: Long?, lastAnswerAt: Long?): Long? {
    if (startedAt == null) return null
    val answered = lastAnswerAt?.takeIf { it >= startedAt }
    return answered?.plus(HIGH_RISK_RECHECK_MS) ?: (startedAt + HIGH_RISK_CHECK_MS)
}

/** 폰에 남긴 작업 음성 기록 한 건. 녹음 파일은 암호화되어 있고, 말한 글자는 남기지 않는다. */
data class TaskVoiceNote(val id: String, val time: Long, val task: String?, val owner: String, val durationMs: Long, val heardOnDevice: Boolean)

/** 보관 기간이 지났거나 주인이 다른 기록은 지운다. 시계가 거꾸로 간 기록도 지운다. */
fun expiredTaskVoices(notes: List<TaskVoiceNote>, owner: String, now: Long, days: Int = TASK_VOICE_KEEP_DAYS): List<TaskVoiceNote> =
    notes.filter { it.owner != owner || now - it.time !in 0..days * 86_400_000L }

fun taskVoiceLabel(task: String?) = task?.let { "${highRiskLabel(it)} · 고위험" } ?: "일반 작업"
