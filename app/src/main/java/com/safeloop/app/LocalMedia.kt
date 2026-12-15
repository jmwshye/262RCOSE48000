package com.safeloop.app

import java.io.File

/** 이 폰에만 있는 사진과 상황 영상(U22). 서버 기록은 여기에 들어가지 않고, 지워도 서버 기록은 그대로다. */
internal data class LocalMedia(val photos: List<File> = emptyList(), val videos: List<File> = emptyList()) {
    val isEmpty get() = photos.isEmpty() && videos.isEmpty()
    val paths get() = (photos + videos).map { it.absolutePath }.toSet()
    /** 사진은 얼굴을 가리기 전 원본 사본까지 함께 지운다. */
    fun delete() { photos.forEach { deleteCapture(it.path) }; videos.forEach { it.delete() } }
    operator fun plus(other: LocalMedia) = LocalMedia((photos + other.photos).distinct(), (videos + other.videos).distinct())
}

private fun capturesDir(filesDir: File) = File(filesDir, "captures").absoluteFile

/** 이 폰에 남은 사진(captures의 jpg, 원본 사본 제외)과 상황 영상(situation의 mp4). except에 든 경로는 빼고 센다. */
internal fun localMedia(filesDir: File, except: Set<String> = emptySet()) = LocalMedia(
    capturesDir(filesDir).listFiles().orEmpty()
        .filter { it.isFile && it.name.endsWith(".jpg") && !it.name.endsWith(".original.jpg") && it.absolutePath !in except }.sortedBy { it.name },
    situationFile(filesDir, "x").parentFile!!.listFiles().orEmpty()
        .filter { it.isFile && it.name.endsWith(".mp4") && it.absolutePath !in except }.sortedBy { it.name })

/** 체험 기록이 쓰는 사진과 체험 호출의 상황 영상. 사진 폴더 밖 경로(예시 그림 등)는 넣지 않는다. */
internal fun previewMedia(state: WorkerState, filesDir: File): LocalMedia {
    val captures = capturesDir(filesDir)
    val photos = (state.risks.flatMap { listOf(it.photo, it.afterPhoto) } + state.peerEvidence.map { it.photo } + state.calls.map { it.photo })
        .filterNotNull().map { File(it).absoluteFile }.filter { it.parentFile == captures && it.isFile }.distinct()
    val videos = state.calls.map { situationFile(filesDir, it.id).absoluteFile }.filter { it.isFile }.distinct()
    return LocalMedia(photos, videos)
}

/** 연결 종료 시트에 보일 개수 문장. */
internal fun mediaCountText(media: LocalMedia) = listOfNotNull(
    media.photos.size.takeIf { it > 0 }?.let { "사진 ${it}장" }, media.videos.size.takeIf { it > 0 }?.let { "상황 영상 ${it}개" }).joinToString(" · ")
