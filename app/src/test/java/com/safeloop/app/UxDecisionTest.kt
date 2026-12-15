package com.safeloop.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 사용자가 고른 U10·U15·U22 결정 중 화면 없이 확인할 수 있는 규칙. U8은 PR #38의 본인 확인을 따른다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UxDecisionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun ownPhoneRemindsEveryThirtySecondsDuringPeerStage() {
        // 감지 0초, 본인 확인 15초, 동료 호출 시작. 서버 사건의 deadline은 다음 호출 시각이라 기준으로 쓰지 않는다.
        val call = WorkerCall("c", subject = "worker-1", stage = "peer", createdAt = 1_000L, deadline = 999_999L)
        fun due(now: Long, last: Long? = null, c: WorkerCall = call) = peerReminderDue(c, "worker-1", now, last)
        // 동료 호출 30초 뒤(감지 45초 뒤)에 처음 울리고, 그 뒤 30초마다 울린다(U10).
        assertFalse(due(1_000L + 44_999L))
        assertTrue(due(1_000L + 45_000L))
        assertFalse(due(1_000L + 60_000L, last = 46_000L))
        assertTrue(due(1_000L + 75_000L, last = 46_000L))
        // 본인이 답했거나, 동료가 도착했거나, 사건이 끝났으면 울리지 않는다.
        assertFalse(due(100_000L, c = call.copy(workerResponse = "okay")))
        assertFalse(due(100_000L, c = call.copy(workerResponse = "help_needed")))
        assertFalse(due(100_000L, c = call.copy(arrivedAt = 50_000L)))
        assertFalse(due(100_000L, c = call.copy(status = "closed")))
        // 동료가 수락하고 오는 중이면 계속 울린다. 내가 대상이 아닌 호출이나 본인 확인 단계는 울리지 않는다.
        assertTrue(due(100_000L, c = call.copy(acceptedBy = "buddy", status = "accepted")))
        assertFalse(peerReminderDue(call, "buddy", 100_000L, null))
        assertFalse(due(100_000L, c = call.copy(stage = "self")))
    }

    @Test fun phoneMediaIsCountedAndPreviewMediaIsKnown() {
        val dir = java.io.File(context.cacheDir, "media-test").apply { deleteRecursively(); mkdirs() }
        val captures = java.io.File(dir, "captures").apply { mkdirs() }
        fun photo(name: String) = java.io.File(captures, name).apply { writeText("x") }
        val mine = photo("mine.jpg"); photo("mine.original.jpg")
        val peer = photo("peer.jpg"); val site = photo("site.jpg")
        val video = situationFile(dir, "call-1").apply { parentFile!!.mkdirs(); writeText("v") }
        situationFile(dir, "call-2").writeText("v")
        // 이 폰에 남은 사진(원본 사본 제외)과 상황 영상을 센다(U22).
        val all = localMedia(dir)
        assertEquals(3, all.photos.size)
        assertEquals(2, all.videos.size)
        assertEquals("사진 3장 · 상황 영상 2개", mediaCountText(all))
        // 체험 기록이 쓰는 것만 체험 사진·영상이다. 사진 폴더 밖 경로는 넣지 않는다.
        val preview = WorkerState.preview().copy(
            peerEvidence = listOf(PeerEvidence("me", "buddy", "checked", 1L, peer.path, peer.path)),
            risks = listOf(WorkerRisk("r", "추락 위험", "2층", "", photo = "/elsewhere/sample.jpg")),
            calls = listOf(WorkerCall("call-1")))
        val used = previewMedia(preview, dir)
        assertEquals(listOf(peer.absoluteFile), used.photos)
        assertEquals(listOf(video.absoluteFile), used.videos)
        // 연결 종료 때는 체험 기록과 현장 사진이 쓰는 것을 빼고 센다.
        val connected = localMedia(dir, used.paths + site.absolutePath)
        assertEquals(listOf(mine.absoluteFile), connected.photos.map { it.absoluteFile })
        assertEquals("사진 1장 · 상황 영상 1개", mediaCountText(connected))
        // 지우면 원본 사본까지 지운다.
        connected.delete()
        assertFalse(mine.exists())
        assertFalse(java.io.File(captures, "mine.original.jpg").exists())
        assertTrue(peer.exists() && site.exists() && video.exists())
        assertTrue(localMedia(java.io.File(dir, "none")).isEmpty)
    }
}
