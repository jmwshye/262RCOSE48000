package com.safeloop.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 큰 119 버튼과 아래 119 띠가 겹치지 않게 하는 판단. 버튼 높이 100, 띠 높이 48로 둔다. */
class DialBandTest {
    private val band = 48f

    @Test fun buttonThatFitsWithoutBandHidesBandEvenWhenBandShrinksViewport() {
        // 띠가 떠 있어 버튼이 57만 보이지만, 띠를 숨기면 100 모두 보인다. 띠가 버튼을 덮은 채 남으면 안 된다.
        assertTrue(dialButtonMostlyVisible(100f, 500f, 557f, 600f, band, bandShowing = true))
    }

    @Test fun onceBandHiddenSameButtonStaysMostlyVisible() {
        assertTrue(dialButtonMostlyVisible(100f, 500f, 600f, 600f, band, bandShowing = false))
    }

    @Test fun buttonFarBelowViewportKeepsBand() {
        // 띠를 숨겨도 10+48=58 < 60이라 띠가 남는다.
        assertFalse(dialButtonMostlyVisible(100f, 500f, 510f, 600f, band, bandShowing = true))
        assertFalse(dialButtonMostlyVisible(100f, 500f, 510f, 600f, band, bandShowing = false))
    }

    @Test fun buttonScrolledPastTopIsNotHelpedByBand() {
        // 위로 스크롤되어 위가 잘린 버튼은 띠와 상관없다.
        assertFalse(dialButtonMostlyVisible(100f, 0f, 50f, 50f, band, bandShowing = true))
    }

    @Test fun fullyHiddenOrEmptyButtonKeepsBand() {
        assertFalse(dialButtonMostlyVisible(100f, 0f, 0f, 900f, band, bandShowing = true))
        assertFalse(dialButtonMostlyVisible(0f, 0f, 0f, 0f, band, bandShowing = true))
    }
}
