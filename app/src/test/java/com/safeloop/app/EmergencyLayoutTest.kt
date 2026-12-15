package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class EmergencyLayoutTest {
    @Test fun callStagesFollowWireframeOrder() {
        val call = WorkerCall("c", subject = "worker", stage = "peer")
        assertEquals(CallStage.CALLING, call.stageFor("worker"))
        assertEquals(CallStage.INCOMING, call.stageFor("me"))
        val accepted = call.accept("me")
        assertEquals(CallStage.GOING, accepted.stageFor("me"))
        assertEquals(CallStage.OTHER_RESPONDER, accepted.stageFor("other"))
        val arrived = accepted.arrive("me")
        assertEquals(CallStage.ARRIVED, arrived.stageFor("me"))
        val observed = arrived.observe("me", "conscious")
        assertEquals(CallStage.WRAP_UP, observed.stageFor("me"))
        assertEquals(CallStage.CLOSED, observed.verify("me", null).stageFor("me"))
    }

    @Test fun incomingCallDoesNotCallHelpRequestNoResponse() {
        // 4편: 본인이 도움을 요청했는데 동료 화면·음성이 "응답하지 않아요"로 나왔다.
        val base = WorkerCall("c", subject = "worker", subjectName = "시험 작업자A", stage = "peer")
        val help = incomingWording(base.copy(workerResponse = "help_needed"))
        assertEquals("시험 작업자A 님이 도움을 요청했어요", help.head)
        assertTrue(help.voice.startsWith("시험 작업자A 님이 도움을 요청했어요."))
        assertEquals("본인이 도움 요청", help.record)
        assertTrue(help.confirmed)
        val okay = incomingWording(base.copy(workerResponse = "okay"))
        assertEquals("시험 작업자A 님이 괜찮다고 응답했어요", okay.head)
        assertTrue(okay.confirmed)
        listOf(help, okay).forEach { assertFalse(it.head.contains("응답하지 않아요")); assertFalse(it.voice.contains("응답하지 않아요")) }
        // 답이 없을 때만 무응답 문구와 시스템 추정.
        val silent = incomingWording(base)
        assertEquals("시험 작업자A 님이 응답하지 않아요", silent.head)
        assertEquals("시스템이 추정", silent.record)
        assertFalse(silent.confirmed)
        // 어느 경우든 내 안전을 먼저 확보하라는 안내는 남는다.
        listOf(help, okay, silent).forEach { assertTrue(it.voice.endsWith("내 안전을 먼저 확보하세요.")) }
    }

    @Test fun directHelpRequestIsNotShownAsImpact() {
        // 직접 도움 요청으로 시작된 호출의 동료 화면에 "충격 감지 17:21"이 나왔다. 사람의 요청을 센서 감지처럼 보였다.
        val impact = WorkerCall("c", subject = "worker", stage = "peer", workerResponse = "help_needed")
        assertEquals("충격 감지", callStartLabel(impact))
        assertEquals("도움 요청", callStartLabel(impact.copy(manual = true)))
        // 충격으로 시작한 뒤 본인이 도움을 요청해도 시작은 충격 감지다.
        assertEquals("충격 감지", callStartLabel(impact.copy(workerResponse = null)))
        assertEquals("충격 감지", callStartLabel(null))
    }

    @Test fun newCallReplacesOnlyFinishedSheets() {
        // 3편: 앞 사건의 "안전 확인 완료" 시트가 열려 있어 새 호출 화면이 저절로 열리지 않았다.
        val me = "buddy"
        val invite = CallRecipient(me, "시험 동료B", "buddy", "sent")
        val call = WorkerCall("old", subject = "worker", subjectName = "시험 작업자A", stage = "peer", recipients = listOf(invite))
        // 열린 호출 시트가 없거나, 끝났거나, 다른 동료가 맡았거나, 내가 거절했으면 새 호출이 앞에 온다.
        assertTrue(newCallMayReplace(null, me))
        assertTrue(newCallMayReplace(call.copy(status = "closed"), me))
        assertTrue(newCallMayReplace(call.copy(status = "accepted", acceptedBy = "crew"), me))
        assertTrue(newCallMayReplace(call.copy(recipients = listOf(invite.copy(declinedAt = 1L))), me))
        // 아직 답하지 않은 호출, 내가 대응 중인 사건, 내 사건은 밀어내지 않는다.
        assertFalse(newCallMayReplace(call, me))
        assertFalse(newCallMayReplace(call.copy(status = "accepted", acceptedBy = me), me))
        assertFalse(newCallMayReplace(call.copy(status = "accepted", acceptedBy = me, arrivedAt = 1L), me))
        assertFalse(newCallMayReplace(call.copy(subject = me), me))
    }

    @Test fun emergencyStripNeverLeaves119Hidden() {
        // 3-4·3-5·3-7은 아래 고정 줄 왼쪽 반에 119가 있어 띠가 없어도 된다(12/12).
        val docked = setOf(CallStage.INCOMING, CallStage.GOING, CallStage.WRAP_UP)
        docked.forEach {
            assertFalse(it.name, emergencyStripVisible(it, dialShown = false))
            assertFalse(it.name, emergencyStripVisible(it, dialShown = true))
        }
        // 다른 긴급 화면은 화면 안 큰 119가 보이는 동안만 띠를 숨기고, 가려지거나 없으면 띠를 보인다(12/10).
        CallStage.entries.filter { it !in docked }.forEach {
            assertFalse(it.name, emergencyStripVisible(it, dialShown = true))
            assertTrue(it.name, emergencyStripVisible(it, dialShown = false))
        }
        assertTrue(emergencyStripVisible(null, dialShown = false))
    }

    @Test fun nextStepOrScreenStartsFromTop() {
        // 도착했어요(3-5 → 3-6), 상태 알리기(3-6 → 3-7), 보고서 열기는 모두 새 스크롤로 시작한다.
        assertNotEquals(sheetScrollKey("call:c", CallStage.GOING), sheetScrollKey("call:c", CallStage.ARRIVED))
        assertNotEquals(sheetScrollKey("call:c", CallStage.ARRIVED), sheetScrollKey("call:c", CallStage.WRAP_UP))
        assertNotEquals(sheetScrollKey("call:c", CallStage.WRAP_UP), sheetScrollKey("report:c", null))
        // 같은 단계에서 폴링으로 내용이 바뀌어도 스크롤은 그대로 둔다.
        assertEquals(sheetScrollKey("call:c", CallStage.GOING), sheetScrollKey("call:c", CallStage.GOING))
    }

    @Test fun timerShrinksToFitButNotBelowMinimum() {
        assertEquals(160, timerRingSize(viewport = 600, above = 200, min = 96, max = 160))
        assertEquals(120, timerRingSize(viewport = 320, above = 200, min = 96, max = 160))
        assertEquals(96, timerRingSize(viewport = 250, above = 200, min = 96, max = 160))
    }

    @Test fun selfCheckDialogKeepsButtonsAboveNavigationBar() {
        // 720×1280 화면, 상태 바 48px, 내비게이션 바 96px → 안전 영역 48~1184.
        // 에뮬레이터에서 본 대화상자: 상태 바 아래(48)에서 1280px 높이로 그려져 화면 밖까지 내려감.
        assertEquals(0 to 144, dialogSafePadding(dialogTop = 48, dialogHeight = 1280, safeTop = 48, safeBottom = 1184))
        // 화면 전체를 덮는 대화상자라면 상태 바·내비게이션 바만큼 비운다.
        assertEquals(48 to 96, dialogSafePadding(dialogTop = 0, dialogHeight = 1280, safeTop = 48, safeBottom = 1184))
        // 이미 안전 영역 안이면 비우지 않는다.
        assertEquals(0 to 0, dialogSafePadding(dialogTop = 48, dialogHeight = 1136, safeTop = 48, safeBottom = 1184))
    }

    @Test fun tapRightAfterShiftIsDropped() {
        assertFalse(shiftAccepts(movedAt = 1_000, now = 1_000))
        assertFalse(shiftAccepts(movedAt = 1_000, now = 1_000 + SHIFT_GUARD_MS - 1))
        assertTrue(shiftAccepts(movedAt = 1_000, now = 1_000 + SHIFT_GUARD_MS))
    }

    @Test fun sheetNoteStaysOnlyForSameStep() {
        // 3-5에서 도착했어요 → 3-6에 뜬 문구는 3-6 동안 남고(4초 뒤 빠지며 상태 선택이 밀리지 않게), 3-7로 넘어가면 지운다.
        val note = SheetNote(sheetScrollKey("call:c", CallStage.ARRIVED), "응답을 저장했어요.")
        assertEquals("응답을 저장했어요.", note.textFor(sheetScrollKey("call:c", CallStage.ARRIVED)))
        assertNull(note.textFor(sheetScrollKey("call:c", CallStage.WRAP_UP)))
        assertNull(note.textFor(null))
        assertNull((null as SheetNote?).textFor("call:c|ARRIVED"))
    }
}
