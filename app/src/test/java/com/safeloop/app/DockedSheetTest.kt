package com.safeloop.app

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class DockedSheetTest {
    @get:Rule(order = 0) val controllers = ControllerRule()
    @get:Rule(order = 1) val rule = createComposeRule()

    @Test fun regularSheetKeepsStripAndTabsInPlace() {
        controllers.app.getSharedPreferences("worker-session", Context.MODE_PRIVATE).edit().putBoolean("hasStarted", true).commit()
        val controller = controllers.controller()
        var dialed = 0
        val actions = WorkerActions(dial = { dialed++ }, capture = { _, _ -> }, attend = {}, monitor = {}, export = { _, _, _, _ -> },
            notificationSettings = {}, notifications = {})
        rule.setContent { WorkerTheme { WorkerApp(controller, actions) } }
        rule.onNodeWithText("출근하기").performClick()
        // 일반 시트는 119 띠와 탭 위까지만 덮는다(U15).
        rule.onNodeWithTag(DOCKED_SHEET).assertExists()
        rule.onNodeWithText("오늘의 출근", substring = true).assertExists()
        // 띠는 하나만 있고 제자리에서 눌린다(시트 안에 띠를 또 그리지 않는다).
        assertEquals(1, rule.onAllNodesWithTag(EMERGENCY_STRIP).fetchSemanticsNodes().size)
        rule.onNodeWithTag(EMERGENCY_STRIP).performClick()
        assertEquals(1, dialed)
        // 탭을 누르면 시트를 닫고 그 화면으로 간다.
        rule.onNodeWithText("기록").performClick()
        rule.onNodeWithTag(DOCKED_SHEET).assertDoesNotExist()
        rule.onNodeWithText("오늘의 출근", substring = true).assertDoesNotExist()
    }
}
