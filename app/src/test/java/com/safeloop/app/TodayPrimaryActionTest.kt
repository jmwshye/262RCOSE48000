package com.safeloop.app

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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

/** 12/10 출근 직후 화면: 큰 버튼은 하나만, 작업 전 확인은 남은 개수로 저장 버튼을 설명한다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1500dp")
class TodayPrimaryActionTest {
    @get:Rule val rule = createComposeRule()
    // 실제 현장에 연결된 출근 상태. 체험 모드는 감시 꺼짐 안내를 보이지 않는다.
    private val working = WorkerState.preview().attend().let { s ->
        val shift = s.work.first { it.end == null && !it.sample }
        s.copy(preview = false, lastSyncedAt = 1L, siteId = "site", liveAttendanceId = shift.id, work = s.work.map { if (it.id == shift.id) it.copy(siteId = "site") else it })
    }

    @Test fun monitorOffMakesTurningItOnTheOnlyBigButton() {
        var turnedOn: Boolean? = null
        rule.setContent { WorkerTheme { TodayAction(working.copy(monitoring = false), false, {}, {}, onMonitoring = { turnedOn = it }) } }
        rule.onNodeWithText("감시 켜기").performClick()
        assertEquals(true, turnedOn)
        assertEquals(0, rule.onAllNodesWithText("3가지 확인하기").fetchSemanticsNodes().size)
    }

    @Test fun monitorOnKeepsChecklistButton() {
        rule.setContent { WorkerTheme { TodayAction(working.copy(monitoring = true), false, {}, {}) } }
        rule.onNodeWithText("3가지 확인하기").assertExists()
        assertEquals(0, rule.onAllNodesWithText("감시 켜기").fetchSemanticsNodes().size)
    }

    @Test fun monitorOffCardHasNoSecondButton() {
        var turnedOn: Boolean? = null
        rule.setContent { WorkerTheme { HomePage(working.copy(monitoring = false), onMonitoring = { turnedOn = it }) } }
        rule.onNodeWithText("움직임 감시가 꺼져 있어요").assertExists()
        // 안내 상자에는 버튼이 없고, 화면 전체에서 "감시 켜기"는 한 번만 나온다.
        assertEquals(1, rule.onAllNodesWithText("감시 켜기").fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithText("3가지 확인하기").fetchSemanticsNodes().size)
        rule.onNodeWithText("감시 켜기").performClick()
        assertEquals(true, turnedOn)
    }

    @Test fun themeBreaksKoreanByWord() {
        // 앱 전체 글자는 한글을 단어 단위로 줄바꿈한다(12/10). 폰 언어가 영어여도 한글 규칙을 쓴다.
        var style: androidx.compose.ui.text.TextStyle? = null
        rule.setContent { WorkerTheme { style = androidx.compose.material3.LocalTextStyle.current } }
        rule.waitForIdle()
        assertEquals(androidx.compose.ui.text.style.LineBreak.WordBreak.Phrase, style!!.lineBreak.wordBreak)
        assertEquals("ko", style!!.localeList!!.first().language)
    }

    // 12/12 개편: 한 화면에 질문 하나. 꺼진 버튼은 왜 꺼졌는지 말하고, 마지막 질문에서만 저장한다.
    @Test fun checklistButtonSaysWhatComesNext() {
        assertEquals("하나를 골라 주세요", checklistNextLabel(listOf("", "", ""), 0))
        assertEquals("다음", checklistNextLabel(listOf("확인", "", ""), 0))
        assertEquals("하나를 골라 주세요", checklistNextLabel(listOf("확인", "모름", ""), 2))
        assertEquals("저장", checklistNextLabel(listOf("확인", "모름", "개선 필요"), 2))
    }

    @Test fun checklistAsksOneQuestionAtATime() {
        var saved: List<String>? = null
        rule.setContent {
            WorkerTheme {
                val choice = rememberChecklist(listOf("", "", ""))
                androidx.compose.foundation.layout.Column {
                    ChecklistSheet(choice)
                    ChecklistActions(choice, false) { saved = it }
                }
            }
        }
        rule.onNodeWithText("1 / 3", substring = true).assertExists()
        rule.onNodeWithText("하나를 골라 주세요").assertIsNotEnabled()
        rule.onNodeWithText("확인했어요").performClick()
        rule.onNodeWithText("다음").assertIsEnabled().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("2 / 3", substring = true).assertExists()
        rule.onNodeWithText("잘 모르겠어요").performClick()
        rule.onNodeWithText("다음").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("고쳐야 해요").performClick()
        rule.onNodeWithText("고친 뒤에 일을 시작해 주세요.").assertExists()
        rule.onNodeWithText("저장").assertIsEnabled().performClick()
        assertEquals(listOf("확인", "모름", "개선 필요"), saved)
    }

    @Test fun reopenedChecklistStartsAtFirstUnanswered() {
        rule.setContent {
            WorkerTheme {
                val choice = rememberChecklist(listOf("확인", "모름", ""))
                androidx.compose.foundation.layout.Column { ChecklistSheet(choice); ChecklistActions(choice, false) {} }
            }
        }
        rule.onNodeWithText("3 / 3", substring = true).assertExists()
        rule.onNodeWithText("이전").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("2 / 3", substring = true).assertExists()
    }
    // 12/11 B안: 큰 버튼이 여는 할 일의 줄은 두 번째 길이 되지 않는다. 다른 할 일은 줄에서 열 수 있다.
    @Test fun currentTaskRowIsNotASecondWayIn() {
        val opened = mutableListOf<String>()
        val s = working.copy(monitoring = true, buddyId = "buddy", buddyAttendanceId = "buddy-shift")
        assertEquals("checklist", todayCurrentTask(s))
        // HomePage는 여러 덩어리를 바로 내보내므로 실제 화면처럼 Column에 넣어야 겹치지 않는다.
        rule.setContent { WorkerTheme { androidx.compose.foundation.layout.Column { HomePage(s, onSheet = { opened += it }, pinned = true) } } }
        rule.onNodeWithText("1. 작업 전 3가지 확인").performClick()
        assertEquals("row1", emptyList<String>(), opened)
        rule.onNodeWithText("2. 동료와 서로 찍기").performClick()
        assertEquals(listOf("peer"), opened)
    }

    @Test fun afterChecksThePeerRowIsTheCurrentTask() {
        val s = working.copy(monitoring = true, checks = listOf("확인", "확인", "확인"), buddyId = "buddy", buddyAttendanceId = "buddy-shift")
        assertEquals("peer", todayCurrentTask(s))
        // 감시가 꺼져 있으면 큰 버튼은 감시 켜기라 어느 줄도 막지 않는다.
        assertNull(todayCurrentTask(s.copy(monitoring = false)))
    }
}
