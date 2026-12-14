package com.safeloop.app

import android.Manifest
import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val HIGH_RISK_TASKS = listOf("scaffold", "ladder", "opening", "aerial_lift")

// 2-4 지금 하는 작업 말하기. 녹음은 이 폰에만 암호화해서 두고, 말한 글자는 화면 판단에만 쓰고 버린다.
@Composable fun TaskVoiceSheet(s: WorkerState, onKeep: (ByteArray, String?, Boolean) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val recorder = remember { TaskVoiceRecorder() }
    var phase by remember { mutableStateOf("idle") }      // idle → recording → hearing → result / choose
    var pcm by remember { mutableStateOf<ByteArray?>(null) }
    var heard by remember { mutableStateOf<List<String>>(emptyList()) }
    var guess by remember { mutableStateOf<TaskGuess>(TaskGuess.Ordinary) }
    var onDevice by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var seconds by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) { onDispose { recorder.cancel() } }

    fun stop() {
        if (phase != "recording") return
        val audio = recorder.stop()
        if (audio.size < TASK_VOICE_RATE) { phase = "idle"; note = "너무 짧아요. 버튼을 누르고 1초 이상 말해 주세요."; return }  // 0.5초 미만
        pcm = audio
        if (!OnDeviceHearing.available(context)) { onDevice = false; phase = "choose"; return }
        phase = "hearing"
        OnDeviceHearing.transcribe(context, audio) { found ->
            heard = found
            onDevice = found.isNotEmpty()
            guess = guessTask(found)
            phase = if (found.isEmpty()) "choose" else "result"
        }
    }
    fun begin() {
        note = null
        if (recorder.start(onLimit = ::stop)) { seconds = 0; phase = "recording" } else note = "마이크를 쓸 수 없어요. 다른 앱이 마이크를 쓰고 있는지 확인해 주세요."
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) begin() else note = "마이크 권한이 있어야 녹음할 수 있어요." }
    LaunchedEffect(phase) { while (phase == "recording") { delay(1_000); seconds++ } }
    fun keep(task: String?) { pcm?.let { onKeep(it, task, onDevice) }; pcm = null; onClose() }

    note?.let { SmallNote(it, amber = true) }
    when (phase) {
        "idle" -> {
            ScreenHead("지금 하는 작업을\n말로 남겨요", "버튼을 누르고 \"사다리 위에서 배관 작업 중이에요\"처럼 말해 주세요.")
            SLButton("누르고 말하기", { if (VoiceListener.hasMicrophone(context)) begin() else permission.launch(Manifest.permission.RECORD_AUDIO) }, icon = "mic", large = true)
            TaskVoicePrivacy()
        }
        "recording" -> {
            SLPill("녹음 중 · ${seconds}초 / ${TASK_VOICE_MAX_MS / 1000}초", danger = true)
            ScreenHead("듣고 있어요", "다 말했으면 아래 버튼을 눌러 주세요. ${TASK_VOICE_MAX_MS / 1000}초가 되면 저절로 멈춰요.")
            SLButton("다 말했어요", ::stop, icon = "check", large = true)
            GhostButton("녹음 지우고 닫기", { recorder.cancel(); onClose() })
        }
        "hearing" -> {
            ScreenHead("폰 안에서\n알아듣는 중이에요", "인터넷으로 보내지 않아요.")
        }
        "result" -> {
            SLCard {
                Text("알아들은 말", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Muted)
                Text(heard.firstOrNull().orEmpty(), fontSize = 17.sp, lineHeight = 25.sp, color = Ink)
                NoteText("이 글자는 저장하지 않아요. 녹음만 이 폰에 남아요.")
            }
            when (val g = guess) {
                is TaskGuess.Known -> {
                    ScreenHead("${highRiskLabel(g.task)}\n맞아요?", "맞으면 고위험 작업으로 기록해요.")
                    SLButton("네, 고위험 작업이에요", { keep(g.task) }, icon = "check", large = true)
                    SLButton("다른 작업이에요", { phase = "choose" }, secondary = true)
                }
                TaskGuess.HighPlace -> {
                    ScreenHead("높은 곳 작업 같아요", "어떤 작업인지 골라 주세요.")
                    TaskChoices(::keep)
                }
                TaskGuess.Ordinary -> {
                    ScreenHead("일반 작업으로\n기록할까요?", "고위험 작업에 해당하는 말을 찾지 못했어요.")
                    SLButton("네, 일반 작업이에요", { keep(null) }, icon = "check", large = true)
                    SLButton("고위험 작업이에요", { phase = "choose" }, secondary = true)
                }
            }
            GhostButton("녹음 지우고 닫기", { pcm = null; onClose() })
        }
        else -> {  // choose: 직접 고르기. 폰 안 인식이 없거나 알아듣지 못했을 때도 여기로 온다.
            if (!onDevice) SmallNote(if (OnDeviceHearing.available(context)) "말을 알아듣지 못했어요. 작업을 직접 골라 주세요. 녹음은 그대로 남아요." else "이 폰은 폰 안 음성 인식을 쓸 수 없어요. 말한 내용을 밖으로 보내지 않도록 작업은 직접 골라 주세요. 녹음은 그대로 남아요.")
            ScreenHead("어떤 작업이에요?")
            TaskChoices(::keep)
            GhostButton("녹음 지우고 닫기", { pcm = null; onClose() })
        }
    }
}

/** 장갑 낀 손으로도 누를 수 있게 큰 버튼으로 고른다. */
@Composable private fun TaskChoices(onPick: (String?) -> Unit) {
    HIGH_RISK_TASKS.forEach { task -> SLButton(highRiskLabel(task), { onPick(task) }, secondary = true) }
    SLButton("고위험 작업이 아니에요", { onPick(null) }, secondary = true)
}

@Composable private fun TaskVoicePrivacy() {
    SLCard /* 12/14: 파랑은 "해야 할 일"이라 정보 카드는 흰 판(2.2) */ {
        Text("녹음은 이렇게 다뤄요", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
        Text("· 이 폰에만 잠가서 저장해요\n· 말은 폰 안에서만 알아들어요. 인터넷으로 보내지 않아요\n· ${TASK_VOICE_KEEP_DAYS}일이 지나거나 계정이 바뀌면 지워져요\n· 나만 다시 들을 수 있어요",
            fontSize = 14.sp, lineHeight = 22.sp, color = Ink)
    }
}

// 2-5 고위험 작업 끝나셨나요? 버튼, 말, 글 중 편한 것으로 답한다. 장갑을 끼면 버튼이나 말이 편하다.
@Composable fun HighRiskCheckSheet(s: WorkerState, busy: Boolean, onAnswer: (EndAnswer) -> Unit) {
    val context = LocalContext.current
    var typed by remember { mutableStateOf("") }
    var listening by remember { mutableStateOf(false) }
    var heard by remember { mutableStateOf("") }
    var missed by remember { mutableStateOf(false) }
    val canHear = remember { VoiceListener.availableOnDevice(context) }
    fun answer(candidates: List<String>) {
        val read = readEndAnswer(candidates)
        if (read == EndAnswer.UNKNOWN) missed = true else onAnswer(read)
    }
    val listener = remember { VoiceListener(context, continuous = false, onPartial = { heard = it }, onDone = { text -> listening = false; if (text.isNotBlank()) answer(listOf(text)) }, onDevice = true) }
    DisposableEffect(Unit) { onDispose { listener.stop() } }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) { heard = ""; listening = true; listener.start() } }

    SLPill("${highRiskLabel(s.highRiskTask)} · ${clockText(s.highRiskStartedAt)} 시작", amber = true)
    ScreenHead("고위험 작업\n끝나셨나요?", "작업 중이면 안전한 곳에서 답해 주세요. 급하지 않아요.")
    if (missed) SmallNote("잘 못 알아들었어요. 버튼으로 골라 주세요.", amber = true)
    SLButton("끝났어요", { onAnswer(EndAnswer.ENDED) }, enabled = !busy, icon = "check", large = true)
    SLButton("아직 하는 중이에요", { onAnswer(EndAnswer.CONTINUING) }, enabled = !busy, secondary = true, large = true)
    if (canHear) {
        SLButton(if (listening) "듣고 있어요 · 눌러서 끝내기" else "말로 답하기", {
            when {
                listening -> { listener.stop(); listening = false; if (heard.isNotBlank()) answer(listOf(heard)) }
                VoiceListener.hasMicrophone(context) -> { heard = ""; missed = false; listening = true; listener.start() }
                else -> permission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }, enabled = !busy, secondary = true, icon = "mic")
        if (listening) NoteText(heard.ifBlank { "예: 끝났어요 / 아직이요" })
    }
    HorizontalDivider(color = Line)
    SLField("글로 답하기", typed, { typed = it; missed = false }, placeholder = "예: 끝났어요")
    SLButton("보내기", { answer(listOf(typed)) }, enabled = !busy && typed.isNotBlank(), secondary = true)
    NoteText("'아직'이라고 답하면 ${HIGH_RISK_RECHECK_MS / 60_000}분 뒤에 다시 물어요. 답하지 않아도 불이익은 없어요.", center = true)
}

// 6-x 내 작업 음성 기록. 본인만 다시 들을 수 있다.
@Composable fun TaskVoiceListSheet(notes: List<TaskVoiceNote>, open: suspend (TaskVoiceNote) -> java.io.File, onFeedback: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf<String?>(null) }
    fun stopPlay() { runCatching { player?.stop(); player?.release() }; player = null; playing = null }
    DisposableEffect(Unit) { onDispose { stopPlay() } }
    NoteText("이 폰에만 있는 녹음이에요. ${TASK_VOICE_KEEP_DAYS}일이 지나면 저절로 지워져요.")
    if (notes.isEmpty()) EmptyState("mic", "남긴 녹음이 없어요", "오늘 탭의 '지금 하는 작업 말하기'로 남길 수 있어요.")
    notes.forEach { item ->
        SLCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(taskVoiceLabel(item.task), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
                    Text("${java.time.Instant.ofEpochMilli(item.time).atZone(koreaZone).format(java.time.format.DateTimeFormatter.ofPattern("M월 d일 HH:mm"))} · ${item.durationMs / 1000}초", fontSize = 14.sp, color = Muted)
                }
            }
            SLButton(if (playing == item.id) "멈추기" else "다시 듣기", {
                if (playing == item.id) stopPlay() else scope.launch {
                    stopPlay()
                    runCatching {
                        val file = open(item)
                        player = MediaPlayer().apply { setDataSource(file.path); setOnCompletionListener { stopPlay(); file.delete() }; prepare(); start() }
                        playing = item.id
                    }.onFailure { onFeedback("녹음을 열 수 없어요.") }
                }
            }, secondary = true, icon = "mic")
        }
    }
}
