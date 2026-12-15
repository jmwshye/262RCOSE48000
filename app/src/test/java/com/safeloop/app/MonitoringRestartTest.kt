package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class MonitoringRestartTest {
    @Test fun restartsOnlyCarriedShiftInSameMode() {
        // 프로세스가 죽어 감시가 꺼졌고, 휴대 중인 근무가 있으면 앱을 열 때 다시 켠다(U9).
        assertTrue(shouldRestartMonitoring("carried", "shift-1", previewMonitoring = false, preview = false))
        // 미휴대·근무 없음·확인 안 됨이면 켜지 않는다.
        assertFalse(shouldRestartMonitoring("not_carried", "shift-1", previewMonitoring = false, preview = false))
        assertFalse(shouldRestartMonitoring("unverified", "shift-1", previewMonitoring = false, preview = false))
        assertFalse(shouldRestartMonitoring("carried", null, previewMonitoring = false, preview = false))
        // 체험 모드에서 켠 감시를 연결 모드에서(또는 반대로) 켜지 않는다.
        assertFalse(shouldRestartMonitoring("carried", "shift-1", previewMonitoring = true, preview = false))
        assertTrue(shouldRestartMonitoring("carried", "work-1", previewMonitoring = true, preview = true))
    }
}
