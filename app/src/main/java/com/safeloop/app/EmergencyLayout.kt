package com.safeloop.app

import android.os.SystemClock
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot

/** 긴급 대응 시트의 단계. 와이어프레임 번호와 맞춘다. */
enum class CallStage { CLOSED, CALLING, OTHER_RESPONDER, INCOMING, GOING, ARRIVED, WRAP_UP }

fun WorkerCall.stageFor(uid: String): CallStage = when {
    status == "closed" -> CallStage.CLOSED
    isSubject(uid) -> CallStage.CALLING                                  // 3-3
    acceptedBy != null && acceptedBy != uid -> CallStage.OTHER_RESPONDER
    acceptedBy == null -> CallStage.INCOMING                             // 3-4
    arrivedAt == null -> CallStage.GOING                                 // 3-5
    observation == null -> CallStage.ARRIVED                             // 3-6
    else -> CallStage.WRAP_UP                                            // 3-7
}

/** 서버 기록에 이 동료의 거절이 남아 있다. 앱에는 거절 버튼이 없지만 서버는 거절을 받는다. */
fun WorkerCall.declinedBy(uid: String) = recipients.any { it.id == uid && it.declinedAt != null }

/**
 * 새로 온 호출(3-4)이 지금 열린 호출 시트를 밀어내고 앞에 와도 되는지(3편).
 * 끝난 사건, 다른 동료가 맡은 사건, 내가 거절한 호출처럼 이 화면에서 더 할 일이 없으면 새 호출을 띄운다.
 * 내 사건, 내가 가는 중·도착·마무리 중인 사건, 아직 답하지 않은 다른 호출은 그대로 두고 알림으로만 알린다.
 */
fun newCallMayReplace(visible: WorkerCall?, uid: String): Boolean = when (visible?.stageFor(uid)) {
    null, CallStage.CLOSED, CallStage.OTHER_RESPONDER -> true
    CallStage.INCOMING -> visible.declinedBy(uid)
    else -> false
}

/**
 * 3-4에서 `확인하러 갈게요`를 누를 수 있는지. 체험 모드는 초대 목록이 없다.
 * 거절 기록이 있어도 아무도 수락하지 않은 동안은 수락할 수 있다(서버와 같은 규칙).
 */
fun WorkerCall.canAnswer(uid: String, preview: Boolean) =
    preview || recipients.any { it.id == uid }

/**
 * 서버 알림 상태(incident_pushes.status)를 화면 글자로. 알림이 가지 않은 것을 `보내는 중`으로 쓰지 않는다(U14).
 * 다친 사람과 달려가는 동료가 보는 글자라 서버 말(발송 불가·실패)이 아니라 사람 말로 쓴다(12/10).
 * 불가와 실패는 보는 사람에게 같은 뜻이라(알림이 안 갔다) 한 말로 쓴다.
 */
fun deliveryLabel(status: String?) = when (status) {
    "sent" -> "알림 보냄"
    "unavailable", "failed" -> "알림 안 감"
    "cancelled" -> "알림 취소"
    else -> "보내는 중"
}

/**
 * 3-3에서 다음에 일어날 일. 아무도 수락하지 않으면 서버가 nextCallAt(=deadline)에 다른 동료를 찾아 부른다.
 * 처음 부른 사람에게 알림이 안 갔을 때 "아무도 안 온다"고 느끼지 않게 남은 시간을 보여 준다(12/10).
 * 찾아도 부를 사람이 없을 수 있어 "부른다"고 약속하지 않고 "찾아서 부른다"고 쓴다.
 */
fun nextCallNote(c: WorkerCall, now: Long, preview: Boolean): String? = when {
    preview || c.acceptedBy != null || c.serverStatus != "calling" -> null
    c.deadline > now -> "수락이 없으면 ${c.remainingSeconds(now)}초 뒤 다른 동료도 찾아서 불러요."
    else -> "다른 동료를 찾고 있어요."
}

/** 3-4 머리 오른쪽. 남은 시간이 0이 되어도 수락할 수 있으니 끝난 것처럼 보이게 두지 않는다(12/10). */
fun incomingTimeLabel(c: WorkerCall, now: Long): String =
    if (c.deadline > now) "${c.remainingSeconds(now)}초 안에 응답" else "아직 수락할 수 있어요"

/**
 * 3-3 머리. 수락 뒤에는 `동료를 부르고 있어요`로 두지 않고(U29),
 * 모든 알림이 발송 불가·실패면 `알렸어요`라고 쓰지 않는다(U14).
 */
fun callingHeadline(c: WorkerCall, preview: Boolean): Pair<String, String> {
    val dial = "움직일 수 있으면 119를 누르세요."
    val responder = c.recipients.firstOrNull { it.acceptedAt != null && it.declinedAt == null }?.name
    if (c.acceptedBy != null) return (if (c.arrivedAt != null) "동료가 도착했어요" else "동료가 오고 있어요") to
        "${responder?.let { "$it 님이" } ?: "동료가"} ${if (c.arrivedAt != null) "현장에 도착했어요" else "확인하러 오고 있어요"}. $dial"
    // 수락자 없음이면 부르고 있다고 쓰지 않는다(9편). 이미 초대된 동료는 계속 수락할 수 있다.
    if (c.serverStatus == "unanswered") return "수락한 동료가 없어요" to "주변 동료나 반장님께 직접 연락하세요. $dial"
    // 체험 모드는 다른 사람에게 알리지 않는다(6편).
    if (preview) return "동료를 부르고 있어요" to "실제 상황이면 안전 동료와 반장님께 알려요. $dial"
    val who = callAudience(c.recipients)
    val reached = c.recipients.any { it.delivery == "sent" || it.receivedAt != null || it.openedAt != null || it.declinedAt != null }
    val undeliverable = c.recipients.isNotEmpty() && c.recipients.all { it.delivery in setOf("unavailable", "failed", "cancelled") }
    return "동료를 부르고 있어요" to when {
        reached -> "$who 알림을 보냈어요. $dial"
        undeliverable -> "$who 알림이 가지 않았어요. 가까이 있는 동료를 부르거나 반장님께 직접 연락하세요. $dial"
        else -> "$who 알리고 있어요. $dial"
    }
}

/** 실제로 부른 사람만 쓴다. 지정 동료가 없는데 `안전 동료`라고 쓰지 않는다. 대상이 아직 없으면 예정된 순서대로 쓴다. */
internal fun callAudience(recipients: List<CallRecipient>): String {
    if (recipients.isEmpty()) return "안전 동료와 반장님께"
    val roles = recipients.map { it.role }.toSet()
    val peers = listOfNotNull("안전 동료".takeIf { "buddy" in roles }, "주변 동료".takeIf { roles.any { it != "buddy" && it != "foreman" } })
    val foreman = "foreman" in roles
    return when {
        peers.isEmpty() -> "반장님께"
        !foreman -> peers.joinToString("와 ") + "에게"
        else -> peers.joinToString(", ") + "와 반장님께"
    }
}

/** 3-3 머리 표시. 본인이 답했으면 `안전 미확인`(무응답)으로 쓰지 않는다(U29). */
fun callingStatus(c: WorkerCall): String? = when (c.workerResponse) {
    "help_needed" -> "본인이 도움 요청"
    "okay" -> "본인이 괜찮다고 응답"
    else -> null
}

/** 3-4 호출 받음의 제목·알람 음성·기록 표시. */
data class IncomingWording(val head: String, val voice: String, val record: String, val confirmed: Boolean)

/**
 * 동료가 받는 호출 문구. 본인이 도움을 요청했거나 괜찮다고 답했으면 무응답(`응답하지 않아요`)으로 쓰지 않고
 * 사람이 확인한 표시로 보인다. 답이 없을 때만 시스템 추정이다(U29).
 */
/** 호출이 시작된 시각에 붙이는 이름. 직접 도움 요청을 센서 감지처럼 보이지 않게 한다(사람 확인과 시스템 추정 구분). */
fun callStartLabel(c: WorkerCall?): String = if (c?.manual == true) "도움 요청" else "충격 감지"

fun incomingWording(c: WorkerCall): IncomingWording {
    val name = c.subjectName
    val safety = "내 안전을 먼저 확보하세요."
    return when (c.workerResponse) {
        "help_needed" -> IncomingWording("$name 님이 도움을 요청했어요", "$name 님이 도움을 요청했어요. $safety", "본인이 도움 요청", true)
        "okay" -> IncomingWording("$name 님이 괜찮다고 응답했어요", "$name 님이 괜찮다고 응답했어요. $safety", "본인이 괜찮다고 응답", true)
        else -> IncomingWording("$name 님이 응답하지 않아요", "$name 님이 응답하지 않아요. $safety", "시스템이 추정", false)
    }
}

/**
 * 시트 아래 119 띠를 보일지.
 * 3-4는 아래 고정 버튼에 119가 있어 띠를 숨긴다.
 * 3-3·3-6·3-8은 화면 안에 큰 119가 있다. 그 버튼이 보이는 동안은 띠를 숨겨 119가 두 번 나오지 않게 하고,
 * 스크롤해 가려지면 띠를 다시 보인다(12/10). 큰 119가 없는 화면(3-5 가는 중, 3-7 마무리, 종료)은 띠를 늘 보인다.
 * dialShown을 알 수 없으면 false라 띠가 보인다. 119가 안 보이는 쪽으로는 틀리지 않는다.
 */
fun emergencyStripVisible(stage: CallStage?, dialShown: Boolean): Boolean = when (stage) {
    // 아래 고정 줄에 119가 있는 단계(12/12): 띠를 또 그리지 않는다.
    CallStage.INCOMING, CallStage.GOING, CallStage.WRAP_UP -> false
    else -> !dialShown
}

/** 시트 화면이나 긴급 단계가 바뀌면 스크롤을 맨 위로 되돌린다. 앞 화면 스크롤을 이어받아 119가 가려지지 않게. */
fun sheetScrollKey(route: String?, stage: CallStage?): String = "$route|${stage ?: ""}"

@Composable fun rememberSheetScroll(key: Any?): ScrollState =
    rememberSaveable(key, saver = ScrollState.Saver) { ScrollState(0) }

/**
 * 3-1 원형 타이머 크기. 위쪽 글자가 차지하고 남은 높이에 맞춰 줄여, 큰 글자·작은 화면에서도
 * 아래 고정 버튼이 타이머를 덮지 않게 한다. 남은 높이가 최소보다 작으면 최소 크기로 두고 스크롤한다.
 */
fun timerRingSize(viewport: Int, above: Int, min: Int, max: Int): Int = (viewport - above).coerceIn(min, max)

/**
 * 3-1 대화상자에서 위·아래로 비워 둘 픽셀(위, 아래). 모두 화면 좌표다.
 * 대화상자가 안전 영역(safeTop~safeBottom) 밖으로 걸친 만큼만 비운다.
 */
fun dialogSafePadding(dialogTop: Int, dialogHeight: Int, safeTop: Int, safeBottom: Int): Pair<Int, Int> =
    (safeTop - dialogTop).coerceAtLeast(0) to (dialogTop + dialogHeight - safeBottom).coerceAtLeast(0)

/**
 * 긴급 시트에서 버튼이 밀린 직후의 누름을 무시하는 시간.
 * 폴링으로 안내 문구가 끼거나 빠지면 버튼이 움직이는데, 이미 손이 가던 누름은 밀리기 전 자리를 노린 것이다(U2).
 */
const val SHIFT_GUARD_MS = 600L

fun shiftAccepts(movedAt: Long, now: Long): Boolean = now - movedAt >= SHIFT_GUARD_MS

/** 긴급 시트 하나의 밀림 감시. 시트 틀이 움직여도(열림·끌기) 안의 버튼을 잠깐 막는다. */
class ShiftGuard(internal val clock: () -> Long = { SystemClock.uptimeMillis() }) {
    private var frame: Offset? = null
    internal var frameMovedAt = Long.MIN_VALUE / 2
        private set
    fun placeFrame(position: Offset) { if (position != frame) { frame = position; frameMovedAt = clock() } }
}

/** 버튼 자리를 잴 기준. 스크롤 안 내용은 스크롤된 내용 자체를 기준으로 삼아, 스크롤은 밀림으로 치지 않는다. */
class ShiftRegion(internal val guard: ShiftGuard) {
    internal var coordinates: LayoutCoordinates? = null
}

internal class ShiftTracker(private val region: ShiftRegion) {
    private var position: Offset? = null
    private var movedAt = Long.MIN_VALUE / 2
    fun place(c: LayoutCoordinates) {
        val offset = region.coordinates?.takeIf { it.isAttached }?.localPositionOf(c, Offset.Zero) ?: c.positionInRoot()
        if (offset != position) { position = offset; movedAt = region.guard.clock() }
    }
    fun accepts(): Boolean = shiftAccepts(maxOf(movedAt, region.guard.frameMovedAt), region.guard.clock())
}

val LocalShiftRegion = staticCompositionLocalOf<ShiftRegion?> { null }

@Composable fun ProvideShiftRegion(region: ShiftRegion?, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalShiftRegion provides region, content = content)

fun Modifier.shiftFrame(guard: ShiftGuard?): Modifier = if (guard == null) this else onGloballyPositioned { guard.placeFrame(it.positionInRoot()) }
fun Modifier.shiftRegion(region: ShiftRegion?): Modifier = if (region == null) this else onGloballyPositioned { region.coordinates = it }

/**
 * 긴급 시트 안 버튼·선택 줄의 누름. 버튼이 방금 움직였으면 누름을 버린다.
 * 119는 exempt로 넘겨 막지 않는다. 잘못 눌려도 전화 화면만 열리고, 막으면 119를 바로 누를 수 없다.
 */
@Composable internal fun guardedClick(onClick: () -> Unit, exempt: Boolean = false): Pair<Modifier, () -> Unit> {
    val region = LocalShiftRegion.current
    if (region == null || exempt) return Modifier to onClick
    val tracker = remember(region) { ShiftTracker(region) }
    val latest by rememberUpdatedState(onClick)
    return Modifier.onGloballyPositioned(tracker::place) to { if (tracker.accepts()) latest() }
}

/** 시트 안 안내 문구. 같은 화면·단계에서는 사라지지 않게 붙들어, 4초 뒤 문구가 빠지며 버튼이 위로 밀리지 않게 한다. */
data class SheetNote(val key: String, val text: String)
fun SheetNote?.textFor(key: String?): String? = this?.takeIf { it.key == key }?.text
