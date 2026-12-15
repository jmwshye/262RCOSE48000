package com.safeloop.app

import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun IncidentProximityCue(callId: String, volume: Float, fixElapsedNanos: Long) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestVolume by rememberUpdatedState(volume)
    val latestFixElapsedNanos by rememberUpdatedState(fixElapsedNanos)
    // 소리는 앱이 앞에 있을 때만 난다. 걸어가는 동안 화면이 꺼져 소리가 말없이 멈추지 않게 안내음이 켜진 동안 화면을 켜 둔다.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(callId, context, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val pool = SoundPool.Builder()
                .setMaxStreams(1)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
            try {
                val loaded = CompletableDeferred<Boolean>()
                pool.setOnLoadCompleteListener { _, _, status -> loaded.complete(status == 0) }
                val sound = pool.load(context, R.raw.incident_proximity_cue, 1)
                if (sound == 0 || !loaded.await()) return@repeatOnLifecycle

                while (isActive) {
                    val ageNanos = SystemClock.elapsedRealtimeNanos() - latestFixElapsedNanos
                    if (ageNanos in 0L..10_000_000_000L) {
                        val gain = latestVolume
                        pool.play(sound, gain, gain, 1, 0, 1f)
                    }
                    delay(1_200)
                }
            } finally {
                pool.release()
            }
        }
    }
}
