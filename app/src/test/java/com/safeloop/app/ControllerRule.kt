package com.safeloop.app

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.impl.TestWorkManagerImpl
import androidx.work.impl.WorkManagerImpl
import androidx.work.impl.close
import androidx.work.impl.utils.taskexecutor.WorkManagerTaskExecutor
import org.junit.rules.ExternalResource

/**
 * WorkerController를 띄우는 Robolectric 화면 시험용.
 * 시험마다 새 WorkManager(메모리 DB)를 쓰고, 끝나면 컨트롤러 코루틴과 WorkManager를 닫는다.
 * 남겨 두면 지난 시험의 DB를 읽던 대기열 구독이 "Illegal connection pointer"를 내고, 다음 화면 시험이 엉뚱하게 실패한다.
 */
class ControllerRule : ExternalResource() {
    private val store = ViewModelStore()
    private var workManager: WorkManagerImpl? = null
    val app: Application get() = ApplicationProvider.getApplicationContext()

    override fun before() {
        val config = Configuration.Builder().build()
        workManager = TestWorkManagerImpl(app, config, WorkManagerTaskExecutor(config.taskExecutor)).also { WorkManagerImpl.setDelegate(it) }
    }

    fun controller(): WorkerController =
        ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[WorkerController::class.java]

    override fun after() {
        store.clear()
        workManager?.close()
        WorkManagerImpl.setDelegate(null)
        workManager = null
    }
}
