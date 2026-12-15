package com.safeloop.app

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 작업 중에는 화면을 보지 않으므로 진동과 소리로 먼저 알린다. 정해진 시간이 지나면 스스로 멈춘다. */
object SafetyAlarm {
    private const val VOICE_MS = 5_000L
    private val handler = Handler(Looper.getMainLooper())
    private val stopLater = Runnable { stop() }
    private var ringLater: Runnable? = null
    private var blink: Runnable? = null
    private var torch: Pair<CameraManager, String>? = null
    private var beeper: AudioTrack? = null
    private var vibrator: Vibrator? = null
    private val alarmSound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    /** 지금 울리는 알람이 어느 호출 알림 것인지. 그 호출을 다른 사람이 맡았다는 소식이 오면 그 알람만 끈다. */
    private var owner: String? = null
    /** 구조 신호가 울리는 중이면 true. 화면에서 끌 수 있어야 한다. */
    var beaconOn by mutableStateOf(false)
        private set

    /** 안내 음성을 먼저 읽고 알람을 울린다. 말소리를 들어야 할 때는 listening=true로 처음에 한 번만 진동한다. 진동음을 마이크가 말로 착각한다. */
    @Synchronized fun start(context: Context, durationMs: Long = 15_000, voice: String? = null, listening: Boolean = false, owner: String? = null) {
        stop()
        this.owner = owner
        val app = context.applicationContext
        if (listening) pulse(app, 700) else vibrate(app)
        if (listening) { if (voice != null) SafetySpeech.say(app, voice, .6f) }
        else {
            ringAfter(app, voiceWait(voice != null, SafetySpeech.enabled(app), SafetySpeech.unavailable))
            if (voice != null) SafetySpeech.say(app, voice, onDone = ::ringNow)
        }
        handler.postDelayed(stopLater, durationMs.coerceAtLeast(1_000))
    }

    /** 15초 안에 응답이 없으면 동료가 찾을 수 있게 사이렌과 손전등을 켠다. */
    @Synchronized fun beacon(context: Context, durationMs: Long = 60_000, voice: String? = null) {
        stop()
        val app = context.applicationContext
        // 시끄러운 현장에서 사이렌은 묻히고 낮에는 손전등이 보이지 않는다. 찾기는 동료 화면의 블루투스·GPS로 한다.
        if (!Features.FINDING_BEACON) { if (voice != null) SafetySpeech.say(app, voice); return }
        vibrate(app)
        ringAfter(app, voiceWait(voice != null, SafetySpeech.enabled(app), SafetySpeech.unavailable))
        if (voice != null) SafetySpeech.say(app, voice, onDone = ::ringNow)
        if (!SituationRecorder.active) startTorch(app)
        beaconOn = true
        handler.postDelayed(stopLater, durationMs)
    }

    /**
     * 동료 호출 단계에 본인이 정신을 차렸을 때 답하도록 짧게 울린다(U10). 찾기용 사이렌이 아니다.
     * 안내 음성·손전등 없이 알람음과 진동만 2초.
     */
    @Synchronized fun remind(context: Context, durationMs: Long = 2_000) {
        stop()
        val app = context.applicationContext
        vibrate(app)
        ringAfter(app, 0)
        handler.postDelayed(stopLater, durationMs)
    }

    /** 듣기가 다시 시작되는 틈에 짧게 울려 주머니 속에서도 알 수 있게 한다. */
    fun pulse(context: Context, durationMs: Long = 250) { runCatching {
        val app = context.applicationContext
        val device = if (Build.VERSION.SDK_INT >= 31) app.getSystemService(VibratorManager::class.java).defaultVibrator else app.getSystemService(Vibrator::class.java)
        device.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE), alarmSound)
    } }

    /** owner가 켠 알람이 아직 울리면 끈다. 다른 알람(본인 충격 감지 등)은 그대로 둔다. */
    @Synchronized fun stopFor(owner: String) { if (this.owner == owner) stop() }

    @Synchronized fun stop() {
        owner = null
        handler.removeCallbacks(stopLater)
        ringLater?.let(handler::removeCallbacks)
        ringLater = null
        runCatching { beeper?.stop() }
        runCatching { beeper?.release() }
        runCatching { vibrator?.cancel() }
        beeper = null
        vibrator = null
        stopTorch()
        beaconOn = false
        SafetySpeech.stop()
    }

    private fun vibrate(app: Context) = runCatching {
        val device = if (Build.VERSION.SDK_INT >= 31) app.getSystemService(VibratorManager::class.java).defaultVibrator
            else app.getSystemService(Vibrator::class.java)
        device.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 300), 0), alarmSound)
        vibrator = device
    }

    /**
     * 안내 음성을 기다리는 시간. 음성을 끄거나 한국어 음성이 없는 폰이면 기다리지 않는다(U11).
     * 음성이 있어도 이 시간은 상한이다. 안내가 먼저 끝나면 그때 바로 울린다.
     */
    internal fun voiceWait(voice: Boolean, speechOn: Boolean, unavailable: Boolean): Long = if (voice && speechOn && !unavailable) VOICE_MS else 0

    /** 안내가 끝났거나 읽을 수 없으면 남은 기다림 없이 울린다. 이미 울렸으면 아무것도 하지 않는다. */
    private fun ringNow() { handler.post { ringLater?.let { handler.removeCallbacks(it); it.run() } } }

    private fun ringAfter(app: Context, delayMs: Long) {
        val task = object : Runnable { override fun run() {
            if (ringLater !== this) return
            ringLater = null
            runCatching { beeper = playBeeps() }
        } }
        ringLater = task
        handler.postDelayed(task, delayMs)
    }

    /**
     * 위험 알림음: 같은 간격의 "삐-삐-삐-삐"를 끊김 없이 계속 울린다(1초에 4번). 중간에 쉬면 위험 신호인지 헷갈린다.
     * 폰에 설정된 기상 알람음을 쓰지 않는다(아침에 깨는 소리라 거부감이 들 수 있다). 사이렌처럼 오르내리지 않아
     * 조용한 곳에서 지나치게 시끄럽지 않으면서 위험 신호로 들린다. 소리 파일 없이 코드로 만들어 어느 폰에서나 같다.
     * 알람 음량(USAGE_ALARM)을 따른다.
     */
    private fun playBeeps(): AudioTrack {
        val pcm = beepPattern(BEEP_RATE)
        val track = AudioTrack.Builder()
            .setAudioAttributes(alarmSound)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(BEEP_RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        track.write(pcm, 0, pcm.size)
        track.setLoopPoints(0, pcm.size, -1)
        track.play()
        return track
    }

    const val BEEP_RATE = 22_050
    const val BEEP_HZ = 2_000.0
    const val BEEP_ON_MS = 130
    const val BEEP_OFF_MS = 120

    /** 되풀이할 한 칸(삐 한 번 + 간격)의 16비트 소리. 끝을 5ms씩 부드럽게 줄여 딸깍 소리를 없앤다. 소리를 내지 않는 순수 함수라 시험할 수 있다. */
    internal fun beepPattern(rate: Int): ShortArray {
        val on = rate * BEEP_ON_MS / 1000
        val off = rate * BEEP_OFF_MS / 1000
        val fade = rate * 5 / 1000
        val out = ShortArray(on + off)
        for (i in 0 until on) {
            val edge = minOf(i, on - 1 - i).coerceAtMost(fade).toDouble() / fade
            out[i] = (kotlin.math.sin(2 * Math.PI * BEEP_HZ * i / rate) * 0.8 * edge * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private fun startTorch(app: Context) = runCatching {
        val manager = app.getSystemService(CameraManager::class.java)
        val id = manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it)[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true } ?: return@runCatching
        torch = manager to id
        var lit = false
        val step = object : Runnable {
            override fun run() {
                lit = !lit
                runCatching { manager.setTorchMode(id, lit) }
                handler.postDelayed(this, 400)
            }
        }
        blink = step
        handler.post(step)
    }

    private fun stopTorch() {
        blink?.let(handler::removeCallbacks)
        blink = null
        torch?.let { (manager, id) -> runCatching { manager.setTorchMode(id, false) } }
        torch = null
    }
}
