package com.safeloop.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1500dp-xhdpi")
class UxScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test fun emergencyAlertAsksBeforeTurningOff() {
        var emergency by mutableStateOf(true)
        val changes = mutableListOf<Pair<Boolean, Boolean>>()
        rule.setContent {
            WorkerTheme { Column { NotificationSwitches(emergency, site = true, busy = false) { e, s -> changes += e to s; emergency = e } } }
        }
        // 스위치를 끄려 해도 바로 끄지 않고 묻는다(U17).
        rule.onAllNodes(isToggleable())[0].performClick()
        assertTrue(changes.isEmpty())
        rule.onNodeWithText("긴급 안전 확인을 끌까요?").assertExists()
        rule.onNodeWithText("켜 두기").performClick()
        assertTrue(changes.isEmpty())
        rule.onNodeWithText("긴급 안전 확인을 끌까요?").assertDoesNotExist()
        // 확인하면 끄고, 꺼져 있는 동안 계속 알린다.
        rule.onAllNodes(isToggleable())[0].performClick()
        rule.onNodeWithText("알림 끄기").performClick()
        assertEquals(listOf(false to true), changes)
        rule.onNodeWithText("긴급 안전 확인이 꺼져 있어요. 동료 호출을 휴대폰 알림으로 받지 못해요.").assertExists()
        // 다시 켤 때는 묻지 않는다.
        rule.onAllNodes(isToggleable())[0].performClick()
        assertEquals(true to true, changes.last())
    }

    @Test fun savedPeerPhotoReturnsToProgress() {
        val state = WorkerState.preview().attend()
        var camera by mutableStateOf<CapturedImage?>(CapturedImage("preview", "peer_check", "preview-buddy", "missing.jpg", false))
        val actions = WorkerActions(dial = {}, capture = { _, _ -> }, attend = {}, monitor = {}, export = { _, _, _, _ -> }, notificationSettings = {}, notifications = {},
            cameraResult = camera, consumeCamera = { camera = null })
        var pending: (() -> Unit)? = null
        rule.setContent {
            WorkerTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PeerSheet(state, busy = false, actions = actions.copy(cameraResult = camera), discardPhoto = {}, onDone = {}) { observed, photo, saved ->
                        assertEquals("착용", observed); assertEquals("missing.jpg", photo); pending = saved
                    }
                }
            }
        }
        rule.onNodeWithText("사진과 확인 저장").performClick()
        // 저장이 끝나기 전에는 그대로 둔다.
        rule.onNodeWithText("사진과 확인 저장").assertExists()
        // 저장되면 찍은 사진의 저장 화면을 닫는다(U26).
        rule.runOnIdle { pending!!.invoke() }
        rule.onNodeWithText("사진과 확인 저장").assertDoesNotExist()
        rule.onNodeWithText("서로 한 장씩", substring = true).assertExists()
    }

    @Test fun disconnectAsksAboutPhoneMedia() {
        val media = LocalMedia(listOf(java.io.File("a.jpg"), java.io.File("b.jpg")), listOf(java.io.File("c.mp4")))
        var deleted = 0; var kept = 0
        var current by mutableStateOf(media)
        rule.setContent { WorkerTheme { Column { DisconnectChoice(current, busy = false, onDelete = { deleted++ }) { kept++ } } } }
        // 이 폰에 남은 사진·상황 영상이 있으면 지울지 남길지 묻는다(U22).
        rule.onNodeWithText("이 폰에 남은 사진 2장 · 상황 영상 1개").assertExists()
        rule.onNodeWithText("상황 영상은 이 폰에만 있어요", substring = true).assertExists()
        rule.onNodeWithText("사진·영상 지우고 전환").performClick()
        rule.onNodeWithText("남기고 전환").performClick()
        assertEquals(1 to 1, deleted to kept)
        // 없으면 지금처럼 버튼 하나다.
        current = LocalMedia()
        rule.onNodeWithText("사진·영상 지우고 전환").assertDoesNotExist()
        rule.onNodeWithText("체험 모드로 전환").performClick()
        assertEquals(2, kept)
    }

    @Test fun pinnedWrapUpButtonSendsTheReasonChosenInTheSheet() {
        val working = WorkerState.preview().attend()
        val call = WorkerCall("c1", subject = "preview-buddy", subjectName = "박철수", zone = "2층 동측", stage = "peer", createdAt = 0, deadline = 15_000)
            .accept(working.uid).copy(arrivedAt = 1000, observation = "conscious")
        val actions = WorkerActions(dial = {}, capture = { _, _ -> }, attend = {}, monitor = {}, export = { _, _, _, _ -> }, notificationSettings = {}, notifications = {})
        val sent = mutableListOf<String>()
        rule.setContent {
            val wrap = rememberWrapUp(call.id)
            WorkerTheme { Column { Column(Modifier.verticalScroll(rememberScrollState())) { CallSheet(call, working, 0, false, actions, {}, {}, wrap) { r, _ -> sent += r } }; WrapUpCallActions(wrap, false, {}) { r, _ -> sent += r } } }
        }
        // 3-7 본문에서 고른 사유가 아래 고정 버튼으로 보내진다.
        rule.onNodeWithText("도움 불필요 확인").performClick()
        rule.onNodeWithText("사진 없이 마무리").performClick()
        assertEquals(listOf("finish:no_help_needed"), sent)
    }

    @Test fun homeWaitsForTodayBeforeOfferingCheckIn() {
        var state by mutableStateOf(WorkerState.live("u", "테스트"))
        rule.setContent { WorkerTheme { Column(Modifier.verticalScroll(rememberScrollState())) { HomePage(state) } } }
        // 서버에서 오늘 기록을 받기 전에는 출근 버튼을 내지 않는다. 이미 출근했는데 '출근하기'가 잠깐 보이는 일을 막는다.
        rule.onNodeWithText("오늘 기록을 불러오고 있어요", substring = true).assertExists()
        assertTrue(rule.onAllNodesWithText("출근하기").fetchSemanticsNodes().isEmpty())
        // 연결이 안 되면 기다리게 두지 않고 출근 화면을 바로 낸다(이 폰에 먼저 저장).
        state = state.copy(connectionProblem = "서버에 연결하지 못했어요")
        rule.waitForIdle()
        rule.onNodeWithText("오늘 기록을 불러오고 있어요", substring = true).assertDoesNotExist()
        assertTrue(rule.onAllNodesWithText("출근하기").fetchSemanticsNodes().isNotEmpty())
    }
}
