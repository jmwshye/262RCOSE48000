package com.safeloop.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmVoiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun alarmWaitsForVoiceOnlyWhenItCanBeSpoken() {
        // 안내 음성을 읽을 수 있을 때만 최대 5초 기다린다.
        assertEquals(5_000L, SafetyAlarm.voiceWait(voice = true, speechOn = true, unavailable = false))
        // 한국어 음성이 없는 폰·음성을 끈 폰·안내가 없는 알람은 바로 울린다(U11).
        assertEquals(0L, SafetyAlarm.voiceWait(voice = true, speechOn = true, unavailable = true))
        assertEquals(0L, SafetyAlarm.voiceWait(voice = true, speechOn = false, unavailable = false))
        assertEquals(0L, SafetyAlarm.voiceWait(voice = false, speechOn = true, unavailable = false))
    }

    @Test fun silencedVoiceLetsAlarmRingAtOnce() {
        SafetySpeech.setEnabled(context, false)
        var done = false
        SafetySpeech.say(context, SafetySpeech.SELF_CHECK) { done = true }
        assertTrue(done)
        SafetySpeech.setEnabled(context, true)
    }
}
