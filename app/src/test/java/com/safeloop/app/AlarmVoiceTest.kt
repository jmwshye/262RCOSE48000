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

    @Test fun alarmBeepsSteadilyWithoutPauses() {
        // 폰의 기상 알람음 대신 같은 간격의 삐-삐-삐-삐를 계속 울린다. 소리는 내지 않고 되풀이할 한 칸의 파형만 본다.
        val rate = SafetyAlarm.BEEP_RATE
        val pcm = SafetyAlarm.beepPattern(rate)
        val on = rate * SafetyAlarm.BEEP_ON_MS / 1000
        val off = rate * SafetyAlarm.BEEP_OFF_MS / 1000
        assertEquals("한 칸 = 삐 한 번 + 간격, 긴 쉼 없음", on + off, pcm.size)
        fun loud(from: Int, to: Int) = (from until to).maxOf { kotlin.math.abs(pcm[it].toInt()) }
        assertTrue("삐 소리가 난다", loud(0, on) > 20_000)
        assertEquals("간격은 조용하다", 0, loud(on, on + off))
        // 1초에 4번(250ms마다) 울린다.
        assertEquals(250, SafetyAlarm.BEEP_ON_MS + SafetyAlarm.BEEP_OFF_MS)
        // 끝을 부드럽게 줄여 딸깍 소리가 나지 않는다.
        assertEquals(0, pcm[0].toInt())
    }

    @Test fun silencedVoiceLetsAlarmRingAtOnce() {
        SafetySpeech.setEnabled(context, false)
        var done = false
        SafetySpeech.say(context, SafetySpeech.SELF_CHECK) { done = true }
        assertTrue(done)
        SafetySpeech.setEnabled(context, true)
    }
}
