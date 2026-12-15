package com.safeloop.app

/**
 * 앱 화면이 지금 앞에 떠 있는지(MainActivity onStart·onStop). 화면이 꺼지거나 다른 앱·카메라로 가면 false다.
 * 감시 서비스와 푸시도 같은 프로세스에서 돌아서 이 값을 같이 본다.
 */
object AppVisibility {
    @Volatile var visible = false
    /** 앱이 떠 있을 때 푸시로 온 소식을 화면 쪽에서 바로 불러오게 한다. 화면 쪽이 없으면 null. 화면 스레드에서 부른다. */
    @Volatile var refresh: (() -> Unit)? = null
}

/**
 * 알림을 소리·배너로 알릴지. 앱이 같은 내용을 지금 화면에 띄우고 있으면 조용히 알림 목록에만 둔다.
 * 같은 내용이 두 번 나오고 배너가 호출 화면 제목과 닫기를 가렸다(1번 사진, 3편). 폰이 주머니에 있거나 화면이 꺼졌거나 다른 앱을 보면 지금처럼 울린다.
 */
internal fun alertsLoudly(appVisible: Boolean, shownInApp: Boolean): Boolean = !(appVisible && shownInApp)

/** 같은 충격의 뒤 알림(서버 답)을 소리 없이 바꾸는 시간. 이보다 늦게 오면 알람이 이미 멈췄으니 다시 울린다. */
const val SELF_FOLLOW_UP_QUIET_MS = 10_000L

/** 충격 한 번에 소리는 한 번. 감지 알림 뒤 곧바로 온 서버 답은 소리 없이 바꾼다. */
internal fun quietFollowUp(sinceAlertMs: Long): Boolean = sinceAlertMs in 0 until SELF_FOLLOW_UP_QUIET_MS

/** 푸시로 온 새 호출을 앱이 떠 있을 때 화면 쪽에 맡긴 뒤, 이 시간 안에 화면 쪽이 알리지 못하면(연결 문제 등) 알림으로 울린다. */
const val PUSH_HANDOFF_MS = 6_000L
