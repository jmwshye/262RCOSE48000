package com.safeloop.app

/**
 * 서버 `GET /incidents/{id}/height`의 `height`를 찾아가는 동료 화면(3-4, 3-5)의 한 줄로 바꾼다.
 * 기준은 사고 난 사람이 출근한 곳이다(서버 basis=check_in). "1층 바닥"이나 "나보다"라고 쓰지 않는다.
 * 숫자는 항상 범위이고 1m 단위로 바깥쪽으로 맞춘다. 범위가 넓으면 숫자를 말하지 않는다(docs/설계-층-추정.md 3장·7장).
 * 결과가 없거나 계산할 수 없으면 null: 줄을 보이지 않는다.
 */
internal fun kmaHeightLine(height: Map<String, Any?>, zone: String = ""): String? {
    val status = height["status"] as? String ?: return null
    if (status == "too_wide") return "높이는 알 수 없어요"
    if (status != "ok" && status != "low_accuracy") return null
    val center = (height["centerM"] as? Number)?.toDouble() ?: return null
    val error = (height["errorM"] as? Number)?.toDouble() ?: return null
    if (heightContradictsFloor(center, error, zone)) return HEIGHT_UNSURE
    val range = FloorEstimate.heightDiffLabel(FloorEstimate.Height(center, error)) ?: return "높이는 알 수 없어요"
    return "출근한 곳보다 $range" + if (status == "low_accuracy") " · 정확도 낮음" else ""
}

/** 구역 이름의 층. "A동 2층"→2, "지하 1층"·"B1층"→-1. 층이 없으면 null(검사하지 않는다). */
internal fun zoneFloor(zone: String): Int? {
    Regex("""(?:지하\s*|B)(\d+)(?!\s*동)""").find(zone)?.let { return -it.groupValues[1].toInt() }
    return Regex("""(\d+)\s*층""").find(zone)?.groupValues?.get(1)?.toInt()?.takeIf { it > 0 }
}

/** 한 층 높이를 이보다 높게 보지 않는다(m). 층 수를 말하려는 값이 아니라 크게 어긋났는지만 보는 넉넉한 상한이다. */
private const val MAX_FLOOR_M = 6.0
/** 지상층 사람의 폰이 출근한 곳보다 이만큼 아래까지는 있을 수 있다고 본다(구덩이·경사·출근한 곳이 높은 경우). */
private const val BELOW_SLACK_M = 10.0
/** 위쪽 여유(m) */
private const val ABOVE_SLACK_M = 5.0

/**
 * 기압 높이 범위가 구역의 층과 통째로 맞지 않는지(12/10 결정 A).
 * 출근한 곳은 보통 지상 근처라고 보고, 그 층에 있던 사람의 폰이 있을 수 있는 높이를 넉넉하게 잡는다.
 * 범위가 그 안과 한 점도 겹치지 않을 때만 true. 예: "A동 2층"인데 출근한 곳보다 46~58m 아래.
 * 날씨 변화·기압계 흐름으로 숫자가 크게 틀렸을 수 있어, 찾아가는 동료에게 숫자를 주지 않는다.
 */
internal fun heightContradictsFloor(center: Double, error: Double, zone: String): Boolean {
    val floor = zoneFloor(zone) ?: return false
    val low = if (floor > 0) -BELOW_SLACK_M else floor * MAX_FLOOR_M - BELOW_SLACK_M
    val high = if (floor > 0) floor * MAX_FLOOR_M + ABOVE_SLACK_M else ABOVE_SLACK_M
    return center + error < low || center - error > high
}

/** 높이가 구역 층과 어긋날 때 숫자 대신 쓰는 말. 위치는 구역 이름과 지도로 찾게 한다. */
const val HEIGHT_UNSURE = "구역 층과 맞지 않아 확인 필요"
