package com.safeloop.app

import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 0단계(처음 한 번) 화면을 폰 없이 그린다. 와이어프레임 0-1~0-5와 캔버스 0줄에 쓴다. 결과는 app/build/outputs/roborazzi. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class OnboardingCaptureTest {
    @get:Rule(order = 0) val controllers = ControllerRule()
    @get:Rule(order = 1) val rule = createComposeRule()
    private val font = FontFamily(Font(File("../backend/assets/fonts/NotoSansKR.ttf")))
    private val actions = WorkerActions({}, { _, _ -> }, {}, {}, { _, _, _, _ -> }, {}, {})

    private fun shot(name: String, stage: String) {
        val controller = controllers.controller()
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                WorkerTheme { ProvideTextStyle(TextStyle(fontFamily = font)) { WorkerOnboarding(stage, controller, actions) } }
            }
        }
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/$name.png")
    }

    @Test fun start() = shot("0-1-start", "welcome")
    @Test fun account() = shot("0-2-account", "signup")
    @Test fun site() = shot("0-3-site", "code")
    @Test fun profile() = shot("0-4-profile", "profile")
    @Test fun permission() = shot("0-5-permission", "permissions")
}
