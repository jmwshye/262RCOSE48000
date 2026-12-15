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
import java.time.LocalDate
import java.time.ZonedDateTime

/** 12/10 현장 디테일: 신고 종류 기본값, 빈 신고 현황판, 알림 목록 날짜, 일당 미입력. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1800dp")
class FieldDetailTest {
    @get:Rule val rule = createComposeRule()
    private val actions = WorkerActions(dial = {}, capture = { _, _ -> }, attend = {}, monitor = {}, export = { _, _, _, _ -> }, notificationSettings = {}, notifications = {})
    private val today = LocalDate.of(2026, 12, 10)
    private fun at(day: LocalDate, hour: Int, minute: Int = 0) = ZonedDateTime.of(day.atTime(hour, minute), koreaZone).toInstant().toEpochMilli()

    @Test fun reportStartsWithoutTypeAndNeedsOne() {
        var sent: String? = null
        val empty = WorkerState.preview().copy(risks = emptyList(), riskCounts = emptyMap())
        rule.setContent { WorkerTheme { androidx.compose.foundation.layout.Column { ReportPage(empty, false, actions, { _, _, category, _, _, _, _ -> sent = category }, {}) } } }
        // 신고가 없으면 빈 현황판 대신 신고 화면부터 보인다.
        rule.onNodeWithText("발견한 위험을", substring = true).assertExists()
        // 종류를 고르기 전에는 보낼 수 없고, 이유를 버튼에 쓴다.
        rule.onNodeWithText("종류를 골라 주세요").assertIsNotEnabled()
        rule.onNodeWithText("감전").performClick()
        // 12/12: 종류 → 사진 → 위치를 한 화면에 하나씩 묻는다. 사진은 없어도 넘어간다.
        rule.onNodeWithText("다음").assertIsEnabled().performClick()
        rule.onNodeWithText("2 / 3 · 사진").assertExists()
        rule.onNodeWithText("사진 없이 다음").performClick()
        rule.onNodeWithText("3 / 3 · 위치").assertExists()
        // 이전으로 돌아가도 고른 종류는 남는다.
        rule.onNodeWithText("이전").performClick()
        rule.onNodeWithText("이전").performClick()
        rule.onNodeWithText("다음").assertIsEnabled().performClick()
        rule.onNodeWithText("사진 없이 다음").performClick()
        rule.onNodeWithText("신고 보내기").assertIsEnabled().performClick()
        assertEquals("감전", sent)
    }

    @Test fun reportListFirstWhenThereAreReports() {
        assertEquals(0, reportStartTab(WorkerState.preview().copy(risks = emptyList(), riskCounts = emptyMap())))
        assertEquals(1, reportStartTab(WorkerState.preview().copy(risks = emptyList(), riskCounts = mapOf("open" to 2))))
    }

    @Test fun timesInTheListCarryTheDayWhenNotToday() {
        assertEquals("16:58", whenText(at(today, 16, 58), today))
        assertEquals("어제 18:00", whenText(at(today.minusDays(1), 18), today))
        assertEquals("12월 8일 13:00", whenText(at(today.minusDays(2), 13), today))
    }

    @Test fun requestsPutOpenFirstThenTodayThenEarlier() {
        val pending = WorkPrompt("p1", "check", at(today, 9), "pending")
        val expiredYesterday = WorkPrompt("p2", "check", at(today.minusDays(1), 18), "unverified")
        val open = WorkerCall("c-open", status = "calling", createdAt = at(today, 10))
        val closedToday = WorkerCall("c-1", status = "closed", createdAt = at(today, 16))
        val closedEarlier = WorkerCall("c-2", status = "closed", createdAt = at(today.minusDays(3), 15))
        val expiredToday = WorkPrompt("p3", "check", at(today, 13), "unverified")
        val g = requestGroups(listOf(expiredYesterday, pending, expiredToday), listOf(closedEarlier, open, closedToday), today)
        assertEquals(listOf(PromptItem(pending), CallItem(open)), g.now)
        // 오늘 것은 최근 것부터.
        assertEquals(listOf(CallItem(closedToday), PromptItem(expiredToday)), g.today)
        assertEquals(listOf(PromptItem(expiredYesterday), CallItem(closedEarlier)), g.earlier)
        assertTrue(requestGroups(emptyList(), emptyList(), today).empty)
    }

    @Test fun ownCallSaysMine() {
        val s = WorkerState.preview()
        val mine = WorkerCall("c", subject = s.uid, subjectName = s.name, zone = "A동 2층", status = "closed", createdAt = System.currentTimeMillis())
        rule.setContent { WorkerTheme { CallSummary(mine, s.uid) {} } }
        rule.onNodeWithText("내 호출", substring = true).assertExists()
        assertEquals(0, rule.onAllNodesWithText("${s.name} 님", substring = true).fetchSemanticsNodes().size)
    }
}
