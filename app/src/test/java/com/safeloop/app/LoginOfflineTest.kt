package com.safeloop.app

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LoginOfflineTest {
    @get:Rule(order = 0) val controllers = ControllerRule()
    @get:Rule(order = 1) val rule = createComposeRule()

    @Test fun loginScreenSurvivesServerGoingDown() {
        // Robolectric은 앱 시작 때 WorkManager를 자동으로 초기화하지 않는다. 컨트롤러가 대기열 상태를 읽으므로 ControllerRule이 시험마다 새로 만든다.
        val controller = controllers.controller()
        val actions = WorkerActions({}, { _, _ -> }, {}, {}, { _, _, _, _ -> }, {}, {})
        rule.setContent { WorkerTheme { WorkerOnboarding("login", controller, actions) } }
        rule.onNodeWithText("다시 만나서 반가워요").assertExists()
        // 서버에 못 닿으면 같은 화면에 안내와 (개발용) 서버 주소 칸이 생긴다. 이때 화면이 꺼지면 안 된다(U16).
        rule.runOnIdle { controller.serverDown = true }
        rule.onNodeWithText("체험 모드로 계속").performScrollTo().assertExists()
        if (BuildConfig.DEBUG) rule.onNodeWithText("서버 주소 저장").performScrollTo().assertExists()
        rule.runOnIdle { controller.serverDown = false }
        rule.onNodeWithText("체험 모드로 계속").assertDoesNotExist()
    }
}
