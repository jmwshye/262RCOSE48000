package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test
import javax.crypto.KeyGenerator

class TaskVoicePolicyTest {
    @Test fun knownTasksIncludingSiteJargon() {
        assertEquals(TaskGuess.Known("ladder"), guessTask(listOf("사다리 위에서 배관 작업 중이에요")))
        assertEquals(TaskGuess.Known("scaffold"), guessTask(listOf("아시바 위에서 거푸집 작업")))
        assertEquals(TaskGuess.Known("scaffold"), guessTask(listOf("비 계 위 작업")))          // 띄어 써도 찾는다
        assertEquals(TaskGuess.Known("aerial_lift"), guessTask(listOf("스카이 타고 외벽 작업")))  // 고소작업대가 외벽보다 먼저
        assertEquals(TaskGuess.Known("opening"), guessTask(listOf("엘리베이터 피트 옆 정리")))
    }

    @Test fun laterCandidateCanCarryTheWord() {
        // 1등 후보가 틀려도 뒤쪽 후보에 맞는 말이 있으면 찾는다.
        assertEquals(TaskGuess.Known("ladder"), guessTask(listOf("사당이 위에서 작업", "사다리 위에서 작업")))
    }

    @Test fun highPlaceWithoutTypeAsksTheWorker() {
        assertEquals(TaskGuess.HighPlace, guessTask(listOf("지붕에서 방수 작업 중")))
        assertEquals(TaskGuess.HighPlace, guessTask(listOf("안전대 걸고 작업해요")))
    }

    @Test fun negationIsNotReadSoTheWorkerConfirms() {
        // "없어"를 읽어 일반 작업으로 넘기지 않는다. 고위험으로 보고 작업자에게 맞는지 묻는다.
        assertEquals(TaskGuess.Known("ladder"), guessTask(listOf("사다리 위인데 안전대가 없어")))
    }

    @Test fun ordinaryWorkAndEmptySpeech() {
        assertEquals(TaskGuess.Ordinary, guessTask(listOf("1층에서 자재 정리 중이에요")))
        assertEquals(TaskGuess.Ordinary, guessTask(emptyList()))
        assertEquals(TaskGuess.Ordinary, guessTask(listOf("  ")))
    }

    @Test fun endAnswers() {
        assertEquals(EndAnswer.ENDED, readEndAnswer(listOf("끝났어요")))
        assertEquals(EndAnswer.ENDED, readEndAnswer(listOf("네")))
        assertEquals(EndAnswer.ENDED, readEndAnswer(listOf("방금 내려왔어")))
        assertEquals(EndAnswer.CONTINUING, readEndAnswer(listOf("아직이요")))
        assertEquals(EndAnswer.CONTINUING, readEndAnswer(listOf("안 끝났어")))      // 끝이 들어 있어도 부정을 먼저 본다
        assertEquals(EndAnswer.CONTINUING, readEndAnswer(listOf("조금 더 해야 돼요")))
        assertEquals(EndAnswer.UNKNOWN, readEndAnswer(listOf("어제")))
        assertEquals(EndAnswer.UNKNOWN, readEndAnswer(listOf("예정대로")))
        assertEquals(EndAnswer.UNKNOWN, readEndAnswer(listOf("")))
    }

    @Test fun checkTimeFollowsStartAndLastAnswer() {
        assertNull(highRiskCheckDue(null, null))
        assertEquals(1_000 + HIGH_RISK_CHECK_MS, highRiskCheckDue(1_000, null))
        assertEquals(5_000 + HIGH_RISK_RECHECK_MS, highRiskCheckDue(1_000, 5_000))
        // 이전 고위험 작업 때 답한 기록은 새 작업에 쓰지 않는다.
        assertEquals(9_000 + HIGH_RISK_CHECK_MS, highRiskCheckDue(9_000, 5_000))
    }

    @Test fun expiredOrOtherOwnersRecordingsAreRemoved() {
        val day = 86_400_000L
        val now = 40 * day
        val notes = listOf(
            TaskVoiceNote("keep", now - day, "ladder", "me", 3_000, true),
            TaskVoiceNote("old", now - 31 * day, null, "me", 3_000, true),
            TaskVoiceNote("other", now - day, null, "someone", 3_000, true),
            TaskVoiceNote("future", now + day, null, "me", 3_000, true),
        )
        assertEquals(listOf("old", "other", "future"), expiredTaskVoices(notes, "me", now).map { it.id })
    }

    @Test fun sealedRecordingOpensOnlyWithTheSameKey() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val audio = ByteArray(32_000) { (it % 251).toByte() }
        val sealed = AesGcmSealer { key }.seal(audio)
        assertFalse(sealed.copyOfRange(12, 44).contentEquals(audio.copyOfRange(0, 32)))  // 저장된 파일은 원래 소리와 다르다
        assertArrayEquals(audio, AesGcmSealer { key }.open(sealed))
        assertThrows(Exception::class.java) { AesGcmSealer { other }.open(sealed) }
        sealed[sealed.size - 1] = (sealed.last() + 1).toByte()
        assertThrows(Exception::class.java) { AesGcmSealer { key }.open(sealed) }      // 한 글자라도 바뀌면 열리지 않는다
    }

    @Test fun wavHeaderDescribesSixteenKiloHertzMono() {
        val header = wavHeader(32_000)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4))
        assertEquals("WAVE", String(header, 8, 4))
        assertEquals(TASK_VOICE_RATE, java.nio.ByteBuffer.wrap(header, 24, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int)
    }
}
