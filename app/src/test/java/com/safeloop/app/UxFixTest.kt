package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

/** 중간·낮음 UX 문제(U13~U31) 중 화면 없이 확인할 수 있는 규칙. */
class UxFixTest {
    private val peer = CallRecipient("me", "가짜 동료", "buddy", "sent")

    @Test fun closedCallShowsWhatPeopleDidNotPushState() {
        // 끝난 호출에는 "발송 불가" 같은 알림 서버 상태를 쓰지 않는다.
        assertEquals("응답 없음", closedRecipientStatus(CallRecipient("f", "반장", "foreman", "unavailable")))
        assertEquals("열람 · 응답 없음", closedRecipientStatus(CallRecipient("b", "동료", "zone", "sent", receivedAt = 1, openedAt = 2)))
        assertEquals("수락", closedRecipientStatus(CallRecipient("c", "동료", "zone", "sent", acceptedAt = 3)))
        assertEquals("참여 어려움", closedRecipientStatus(CallRecipient("d", "동료", "zone", "sent", declinedAt = 3)))
        // 마무리 방법을 모르면 "종료"를 한 번 더 쓰지 않는다.
        assertNull(closedResolutionLabel(null))
        assertEquals("현장 조치 완료", closedResolutionLabel("onsite_action_completed"))
    }

    @Test fun invitedPeerCanStillAnswerWhileNobodyHasAccepted() {
        val call = WorkerCall("c", subject = "worker", stage = "peer", recipients = listOf(peer))
        assertTrue(call.canAnswer("me", preview = false))
        // 서버에 거절 기록이 남아 있어도 아무도 수락하지 않은 동안은 수락할 수 있다.
        val declined = call.copy(recipients = listOf(peer.copy(declinedAt = 5L)))
        assertTrue(declined.declinedBy("me"))
        assertTrue(declined.canAnswer("me", preview = false))
        // 초대 목록에 없으면 연결 모드에서는 누를 수 없다. 체험 모드는 목록 없이 누를 수 있다.
        assertFalse(call.canAnswer("other", preview = false))
        assertTrue(WorkerCall("p", subject = "preview-buddy", stage = "peer").canAnswer("preview-self", preview = true))
    }

    @Test fun callingHeadlineMatchesDelivery() {
        val base = WorkerCall("c", subject = "worker", stage = "peer")
        fun lead(vararg r: CallRecipient) = callingHeadline(base.copy(recipients = r.toList()), preview = false).second
        // 모든 대상이 발송 불가면 "알렸어요"라고 쓰지 않는다(U14).
        val none = lead(peer.copy(delivery = "unavailable"), CallRecipient("f", "가짜 반장", "foreman", "unavailable"))
        assertFalse(none, none.contains("알렸어요"))
        assertTrue(none, none.contains("알림이 가지 않았어요"))
        assertTrue(lead(peer).contains("알림을 보냈어요"))
        assertTrue(lead(peer.copy(delivery = "queued")).contains("알리고 있어요"))
        assertTrue(lead().contains("알리고 있어요"))
        // 지정 동료가 없으면 `안전 동료`라고 쓰지 않는다. 실제로 부른 사람만 쓴다.
        val foreman = CallRecipient("f", "가짜 반장", "foreman", "sent")
        val zone = CallRecipient("z", "가짜 주변", "zone", "sent")
        assertTrue(lead(foreman, zone).startsWith("주변 동료와 반장님께 알림을 보냈어요"))
        assertTrue(lead(foreman).startsWith("반장님께 알림을 보냈어요"))
        assertTrue(lead(peer).startsWith("안전 동료에게 알림을 보냈어요"))
        assertTrue(lead(peer, zone, foreman).startsWith("안전 동료, 주변 동료와 반장님께"))
        assertTrue(lead().startsWith("안전 동료와 반장님께 알리고 있어요"))
        // 모든 문장에 119 안내가 있다.
        listOf(none, lead(peer), lead()).forEach { assertTrue(it, it.contains("119")) }
        // 알림 상태는 서버 말이 아니라 사람 말로 쓰고, 안 간 알림을 "보내는 중"으로 쓰지 않는다(U14).
        assertEquals("알림 안 감", deliveryLabel("unavailable"))
        assertEquals("알림 안 감", deliveryLabel("failed"))
        assertEquals("알림 보냄", deliveryLabel("sent"))
        assertEquals("보내는 중", deliveryLabel("queued"))
        assertEquals("보내는 중", deliveryLabel(null))
        listOf("sent", "unavailable", "failed", "cancelled", null).forEach { assertFalse(deliveryLabel(it).contains("발송")) }
    }

    @Test fun callingShowsWhatHappensNext() {
        val now = 1_000_000L
        val calling = WorkerCall("c", subject = "worker", stage = "peer", serverStatus = "calling", deadline = now + 20_000)
        // 아무도 수락하지 않았으면 남은 시간 뒤 다른 동료를 찾는다고 알린다. 찾아도 없을 수 있어 "찾아서"라고 쓴다.
        assertEquals("수락이 없으면 20초 뒤 다른 동료도 찾아서 불러요.", nextCallNote(calling, now, preview = false))
        assertEquals("다른 동료를 찾고 있어요.", nextCallNote(calling, now + 21_000, preview = false))
        // 수락 뒤, 응답 없음, 본인 확인 중, 체험 모드에는 쓰지 않는다.
        assertNull(nextCallNote(calling.copy(acceptedBy = "me"), now, preview = false))
        assertNull(nextCallNote(calling.copy(serverStatus = "unanswered"), now, preview = false))
        assertNull(nextCallNote(calling.copy(serverStatus = "awaiting_worker"), now, preview = false))
        assertNull(nextCallNote(calling, now, preview = true))
        // 3-4는 시간이 지나도 수락할 수 있으니 끝난 것처럼 쓰지 않는다.
        assertEquals("20초 안에 응답", incomingTimeLabel(calling, now))
        assertEquals("아직 수락할 수 있어요", incomingTimeLabel(calling, now + 21_000))
    }

    @Test fun headlineAfterAcceptanceAndOwnAnswer() {
        val accepted = WorkerCall("c", subject = "worker", stage = "peer", acceptedBy = "me", recipients = listOf(peer.copy(acceptedAt = 3L)))
        // 수락 뒤에는 "동료를 부르고 있어요"로 두지 않는다(U29).
        val (title, lead) = callingHeadline(accepted, preview = false)
        assertEquals("동료가 오고 있어요", title)
        assertTrue(lead, lead.startsWith("가짜 동료 님이 확인하러 오고 있어요"))
        assertEquals("동료가 도착했어요", callingHeadline(accepted.copy(arrivedAt = 4L), preview = false).first)
        assertEquals("동료를 부르고 있어요", callingHeadline(accepted.copy(acceptedBy = null, recipients = emptyList()), preview = false).first)
        // 스스로 도움을 요청했으면 머리 표시가 무응답(안전 미확인)이 아니다.
        assertEquals("본인이 도움 요청", callingStatus(accepted.copy(workerResponse = "help_needed")))
        assertEquals("본인이 괜찮다고 응답", callingStatus(accepted.copy(workerResponse = "okay")))
        assertNull(callingStatus(accepted))
    }

    @Test fun myPeerPhotoIsNotShownAsNotTaken() {
        val state = WorkerState.preview().attend()
        assertFalse(state.waitingForBuddyPhoto())
        // 내가 동료를 찍어 저장했으면 "촬영 전"이 아니라 동료 차례로 보인다(U26).
        val mine = state.copy(peerEvidence = listOf(PeerEvidence(state.uid, "buddy-attendance", "photo_confirmed", 1L, "photo-1")))
        assertTrue(mine.waitingForBuddyPhoto())
        // 동료가 나를 찍은 것만 있으면 아직 내 차례다.
        assertFalse(state.copy(peerEvidence = listOf(PeerEvidence("buddy", "my-attendance", "photo_confirmed", 1L))).waitingForBuddyPhoto())
        // 둘 다 끝나면 서버 상태(사진 교차 확인)를 따른다.
        assertFalse(mine.copy(peerStatus = "photo_confirmed").waitingForBuddyPhoto())
    }

    @Test fun sensorAlertIsClearedOnlyWhenItsIncidentEnded() {
        // 사건이 진행 중 목록에서 빠지면 충격 알림을 지운다(U19).
        assertTrue(sensorAlertEnded("incident-1", setOf("incident-2")))
        assertFalse(sensorAlertEnded("incident-1", setOf("incident-1")))
        // 아직 서버에 못 보낸 신호는 끝난 것이 아니다.
        assertFalse(sensorAlertEnded(null, emptySet()))
    }

    @Test fun offlineBannerHasNoTechnicalText() {
        // 기술 문구 대신 사람이 읽을 문장(U24).
        val refused = userMessage(java.net.ConnectException("Failed to connect to /10.0.2.2:3000"), "연결되면 다시 불러와요.")
        assertEquals("인터넷에 연결하지 못했어요. 연결되면 다시 불러와요.", refused)
        assertFalse(refused.contains("10.0.2.2"))
        // 서버가 준 한국어 문장과 앱이 쓴 한국어 문장은 그대로 쓴다.
        assertEquals("현장 코드를 다시 확인해 주세요.", userMessage(ApiException(404, "SITE_NOT_FOUND", "현장 코드를 다시 확인해 주세요."), "x"))
        assertEquals("먼저 출근 기록을 확인해 주세요.", userMessage(IllegalStateException("먼저 출근 기록을 확인해 주세요."), "x"))
        assertEquals("요청을 처리하지 못했어요. 다시 시도해 주세요.", userMessage(ApiException(500, "HTTP_500", "Internal Server Error"), "다시 시도해 주세요."))
        assertEquals("다시 시도해 주세요.", userMessage(IllegalArgumentException("Failed requirement."), "다시 시도해 주세요."))
    }

    @Test fun peakIsShownWithOneDecimal() {
        // 소수 15자리 대신 한 자리(U25).
        assertEquals("3.4G", peakText(3.4123456789012345))
        assertEquals("최대 충격 3.4G", "최대 충격 " + peakText(3.38))
        assertTrue(impactDetail(WorkerCall("c", peakG = 2.123456789)).contains("최대 2.1G"))
    }

    @Test fun correctionTextKeepsStatusAndReview() {
        // 같은 기록을 다시 열면 보일 요청 한 줄(U27).
        assertEquals("검토 대기 · 출근 시각이 틀려요", correctionText("pending", "출근 시각이 틀려요", null))
        assertEquals("반려 · 메모\n검토 의견 · 원본과 같아요", correctionText("declined", "메모", "원본과 같아요"))
    }

    @Test fun retryClearsOldErrorOnlyDuringSignUp() {
        // 가입·로그인 화면은 오류를 계속 보이므로 다시 시도하면 지운다(U28).
        assertNull(staleFeedback("현장 코드를 다시 확인해 주세요.", "code"))
        // 본 화면은 스낵바가 지운다. 보이는 중인 안내를 끊지 않는다.
        assertEquals("저장했어요", staleFeedback("저장했어요", null))
    }

    @Test fun recordingWithoutCameraIsSkippedButSaid() {
        // 켜 두었는데 카메라 권한이 없으면 건너뛰되 알린다(U30).
        assertEquals(RecordingPlan.NO_CAMERA, recordingPlan(enabled = true, cameraGranted = false))
        assertEquals(RecordingPlan.RECORD, recordingPlan(enabled = true, cameraGranted = true))
        assertEquals(RecordingPlan.OFF, recordingPlan(enabled = false, cameraGranted = false))
    }

    @Test fun traceListShowsKoreanTime() {
        // 에뮬레이터 기본 시간대(UTC)가 아니라 한국 시각(U31).
        assertEquals("12/03 23:01:05", TraceStore.clock(java.time.Instant.parse("2026-12-03T14:01:05Z").toEpochMilli()))
    }

    @Test fun previewPdfWrapsAndSaysItDoesNotDecide() {
        // 글자 하나를 폭 1로 재면 10글자 폭에서 줄을 나눈다. 글자를 버리지 않는다(U21).
        val line = "시스템 기록 · 12:00 감지 또는 체험 호출 생성 · 시스템이 추정 · 최대 3.4G"
        val rows = wrapLine(line, 10f) { it.length.toFloat() }
        assertTrue(rows.all { it.length <= 10 })
        assertEquals(line.replace(" ", ""), rows.joinToString("").replace(" ", ""))
        assertEquals(listOf("짧은 줄"), wrapLine("짧은 줄", 10f) { it.length.toFloat() })
        // 사고를 확정하지 않는다는 문장이 체험 보고서에도 있다.
        assertTrue(previewIncidentLines(WorkerCall("c", createdAt = 1L)).contains(REPORT_DISCLAIMER))
        assertTrue(REPORT_DISCLAIMER.contains("확정하지 않습니다"))
    }

    @Test fun foremanCloseWithoutResponderIsNotCalledAHandledResponse() {
        // 응답 없음 뒤 반장이 대응자 없이 닫았다. "대응을 마쳤어요"·"안전 확인 완료"로 보이지 않는다.
        val byForeman = WorkerCall("c", subject = "worker", stage = "peer", status = "closed", resolution = "no_help_needed", serverStatus = "closed")
        assertTrue(byForeman.closedWithoutResponder)
        assertEquals("반장 확인 종료", callStatus(byForeman, "worker"))
        // 대응자가 있었거나 본인이 괜찮다고 답해 닫힌 경우는 그대로 "안전 확인 완료"다.
        val handled = byForeman.copy(acceptedBy = "buddy")
        val okay = byForeman.copy(resolution = "worker_confirmed_okay")
        for (call in listOf(handled, okay)) {
            assertFalse(call.closedWithoutResponder)
            assertEquals("안전 확인 완료", callStatus(call, "worker"))
        }
        // 아직 닫히지 않았으면 해당하지 않는다.
        assertFalse(byForeman.copy(status = "pending", resolution = null, serverStatus = "unanswered").closedWithoutResponder)
        // 사고 경위 보고서의 종료 기록도 같은 기준으로 쓴다.
        val report = mapOf("status" to "closed", "acceptedAt" to null, "resolution" to "no_help_needed")
        assertEquals("반장 확인 종료", reportEventTitle("incident.closed", report))
        assertEquals("대응 완료", reportEventTitle("incident.closed", report + ("acceptedAt" to "2026-12-04T15:56:30Z")))
        assertEquals("대응 완료", reportEventTitle("incident.closed", report + ("resolution" to "worker_confirmed_okay")))
        assertEquals("본인 응답 없음", reportEventTitle("incident.worker_unanswered", report))
        // 수락 시각을 보내지 않는 응답이면 판단하지 않고 원래 제목을 쓴다.
        assertEquals("대응 완료", reportEventTitle("incident.closed", report - "acceptedAt"))
        // 기록 내보내기의 사건 목록(서버 요약)도 종료 사유·대응자로 구분한다.
        val row = mapOf<String, Any?>("id" to "c", "workerName" to "가짜 작업자", "status" to "closed", "createdAt" to "2026-12-04T15:56:07Z",
            "closedAt" to "2026-12-04T15:57:02Z", "resolution" to "no_help_needed", "responderId" to null)
        assertEquals("반장 확인 종료", callStatus(reportSummaryCall(row, "worker", worker = true), "worker"))
        assertEquals("안전 확인 완료", callStatus(reportSummaryCall(row + ("responderId" to "buddy"), "worker", worker = true), "worker"))
        // 종료 사유를 보내지 않는 서버면 예전처럼 안전 확인 완료로 둔다.
        assertEquals("안전 확인 완료", callStatus(reportSummaryCall(row - "resolution" - "responderId", "worker", worker = true), "worker"))
    }

    @Test fun buddyWhoWillNotBeCalledIsShownFirst() {
        val state = WorkerState.preview().attend().copy(buddyName = "가짜 동료", buddyState = "휴대 중")
        assertEquals("가짜 동료 · 휴대 중", buddySummary(state))
        // 서버가 지금은 이 동료를 부르지 않는다고 하면 휴대·점검 상태보다 먼저 보인다.
        assertEquals("가짜 동료 · 호출 안 됨", buddySummary(state.copy(buddyCallable = false)))
        assertEquals("가짜 동료 · 호출 안 됨", buddySummary(state.copy(buddyCallable = false, peerChecked = true, peerStatus = "photo_confirmed")))
        assertEquals("가짜 동료 · 사진 교차 확인", buddySummary(state.copy(peerChecked = true, peerStatus = "photo_confirmed")))
    }

    @Test fun unansweredAndPreviewHeadlinesDoNotOverclaim() {
        val base = WorkerCall("c", subject = "worker", stage = "peer", recipients = listOf(peer))
        // 9편: 수락자 없음인데 머리가 "동료를 부르고 있어요"였다. 직접 연락 안내를 머리가 한다.
        val (title, lead) = callingHeadline(base.copy(serverStatus = "unanswered"), preview = false)
        assertEquals("수락한 동료가 없어요", title)
        assertTrue(lead, lead.contains("직접 연락") && lead.contains("119"))
        // 수락한 동료가 생기면 수락 머리가 먼저다.
        assertEquals("동료가 오고 있어요", callingHeadline(base.copy(serverStatus = "unanswered", acceptedBy = "me", recipients = listOf(peer.copy(acceptedAt = 3L))), preview = false).first)
        // 6편: 체험 모드는 보내지 않았는데 "알렸어요"라고 썼다.
        val preview = callingHeadline(base, preview = true).second
        assertFalse(preview, preview.contains("알렸어요"))
        assertTrue(preview, preview.startsWith("실제 상황이면") && preview.contains("119"))
    }

    @Test fun previewSamplesUseSingleFloorZones() {
        // 현장은 단층이라 구역을 건물로 나눈다(6편 체험 예시가 "2층"이었다).
        val state = WorkerState.preview()
        val zones = listOf(state.zone, state.buddyZone) + state.risks.map { it.zone } + state.risks.map { it.title } + listOf(WorkerCall("c").zone)
        zones.forEach { assertFalse(it, Regex("[2-9]층").containsMatchIn(it)) }
        // 체험 감시 알림에도 체험 표시가 있다.
        assertTrue(monitoringTitle(preview = true).startsWith("체험 모드"))
        assertFalse(monitoringTitle(preview = false).contains("체험"))
    }
}
