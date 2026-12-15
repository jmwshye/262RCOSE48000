package com.safeloop.app

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * [시안] 움직임 기준 (docs/DESIGN.md 7장).
 * 움직임은 "무엇이 바뀌었는지"를 알릴 때만 쓴다. 꾸밈용 움직임, 반복 움직임, 튀는 곡선은 쓰지 않는다.
 * 119 띠와 긴급 화면은 움직임 때문에 늦어지지 않게 그대로 둔다.
 * 시간(ms)은 시작값이다.
 */
object Motion {
    /** 누름 같은 바로 반응 */
    const val TAP = 90
    /** 선택·색 바뀜 같은 상태 변화 */
    const val STATE = 180
    /** 탭 바꿈, 카드 내용 바뀜 */
    const val PAGE = 220
    /** 사라질 때. 나타날 때보다 짧게 */
    const val EXIT = 120
    /** 일반 시트가 올라올 때 */
    const val SHEET = 260
    /** 완료 표시처럼 한 번뿐인 순간 */
    const val MOMENT = 320
}

/** 빠르게 출발해 부드럽게 멈춘다. 튀거나 되돌아오지 않는다. */
val EaseOut = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/** 폰의 개발자 옵션·접근성에서 "애니메이션 삭제"(배율 0)를 켰는지. 켰으면 모든 움직임을 바로 끝낸다. */
@Composable
fun reduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
            .getOrDefault(false)
    }
}

@Composable
fun <T> motionSpec(ms: Int): FiniteAnimationSpec<T> = if (reduceMotion()) snap() else tween(ms, easing = EaseOut)

/** 선택·사용 가능 여부처럼 색으로 보이는 상태를 부드럽게 바꾼다. 끝 색은 바로 정해지므로 읽기에는 늦지 않다. */
@Composable
fun tone(target: Color, ms: Int = Motion.STATE): Color =
    animateColorAsState(target, motionSpec(ms), label = "tone").value
