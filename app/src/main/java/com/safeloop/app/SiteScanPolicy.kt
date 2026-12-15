package com.safeloop.app

import kotlin.math.roundToLong

// 현장 사진의 보안 규칙. 기기와 서버 없이 시험할 수 있게 순수 함수로 둔다. 설계는 docs/설계-현장사진-보안.md

/** 현장 사진을 폰에 두는 기간. 지나면 지운다. */
const val SITE_SHOT_KEEP_DAYS = 30
/** 위치 추정을 확인 요청에 붙일 수 있는 시간. 오래된 추정은 틀린 곳으로 동료를 보낼 수 있다. */
const val SITE_GUESS_FRESH_MS = 10 * 60_000L

/** 보관 기간이 지나지 않은 사진만 남긴다. 시계가 거꾸로 간 사진도 지운다. */
fun keptShots(shots: List<SiteShot>, now: Long, days: Int = SITE_SHOT_KEEP_DAYS): List<SiteShot> =
    shots.filter { now - it.time in 0..days * 86_400_000L }

/** 현장 사진의 주인. 계정이나 현장이 바뀌면 이전 사람의 사진을 남기지 않는다. */
fun siteScanOwner(uid: String?, siteId: String): String = if (uid.isNullOrBlank()) "preview" else "$uid:$siteId"

/** 저장된 주인과 지금 주인이 다르면 지워야 한다. 주인을 처음 기록하는 경우는 지우지 않는다. */
fun mustWipeSiteScans(saved: String?, current: String): Boolean = saved != null && saved != current

/** 최근 추정만 쓴다. 없거나 오래되면 null */
fun freshGuess(label: String?, at: Long, now: Long): String? =
    label?.takeIf { it.isNotBlank() && now - at in 0..SITE_GUESS_FRESH_MS }

/** 서버로 올리기 전에 모두 통과해야 한다. 막히면 이유를, 통과하면 null을 돌려준다. */
fun siteUploadBlock(preview: Boolean, siteEnabled: Boolean, consentAt: Long?, masked: Boolean): String? = when {
    preview -> "체험 모드의 사진은 올리지 않아요"
    !siteEnabled -> "관리자가 이 현장의 사진 올리기를 켜지 않았어요"
    consentAt == null -> "올라가는 내용을 확인하고 동의해야 해요"
    !masked -> "얼굴을 가린 사진만 올릴 수 있어요"
    else -> null
}

/**
 * 서버로 보내는 항목의 허용 목록. 여기 없는 값(파일 경로, 원본, 기기 정보, 계정)은 보내지 않는다.
 * 시각은 분 단위, 좌표는 약 1m(소수 다섯째 자리)로 줄인다.
 */
fun siteUploadFields(shot: SiteShot): Map<String, Any?> = mapOf(
    "shotId" to shot.id,
    "takenAt" to shot.time / 60_000 * 60_000,
    "floor" to shot.floor,
    "zone" to shot.zone.take(40),
    "heading" to shot.heading?.roundToInt5(),
    "pitch" to shot.pitch?.roundToInt5(),
    "pressure" to shot.pressure,
    "latitude" to shot.latitude?.round5(),
    "longitude" to shot.longitude?.round5(),
    "accuracy" to shot.accuracy,
)

private fun Float.roundToInt5() = (this / 5).roundToLong() * 5
private fun Double.round5() = (this * 100_000).roundToLong() / 100_000.0
