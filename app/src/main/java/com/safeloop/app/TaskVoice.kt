package com.safeloop.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// "지금 하는 작업 말하기"의 녹음, 암호화 보관, 폰 안 음성 인식.
// 녹음과 말한 내용은 서버나 외부 인식 서비스로 보내지 않는다. 판단 규칙은 TaskVoicePolicy.kt

const val TASK_VOICE_RATE = 16_000

/** 마이크 소리를 그대로(PCM) 모은다. 파일로 바로 쓰지 않고 메모리에 두었다가 암호화해서 저장한다. */
class TaskVoiceRecorder {
    @Volatile private var running = false
    private var thread: Thread? = null
    private val buffer = ByteArrayOutputStream()
    var startedAt = 0L; private set

    /** 마이크 권한이 있어야 한다. 시작하지 못하면 false */
    @SuppressLint("MissingPermission")
    fun start(onLimit: () -> Unit): Boolean {
        if (running) return true
        val size = AudioRecord.getMinBufferSize(TASK_VOICE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (size <= 0) return false
        val record = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, TASK_VOICE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size * 2) }.getOrNull() ?: return false
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); return false }
        buffer.reset()
        startedAt = System.currentTimeMillis()
        running = true
        val main = Handler(Looper.getMainLooper())
        thread = Thread({
            val chunk = ByteArray(size)
            val limit = (TASK_VOICE_RATE * 2 * TASK_VOICE_MAX_MS / 1000).toInt()
            runCatching {
                record.startRecording()
                while (running) {
                    val count = record.read(chunk, 0, chunk.size)
                    if (count > 0) synchronized(buffer) { buffer.write(chunk, 0, count) }
                    if (buffer.size() >= limit) { running = false; main.post(onLimit) }
                }
            }
            runCatching { record.stop() }
            record.release()
        }, "task-voice-record").apply { start() }
        return true
    }

    /** 녹음을 멈추고 모은 소리를 돌려준다. */
    fun stop(): ByteArray {
        running = false
        thread?.join(1_000)
        thread = null
        return synchronized(buffer) { buffer.toByteArray().also { buffer.reset() } }
    }

    fun cancel() { stop() }
}

/** 암호화. 열쇠는 폰의 보안 저장소(Android Keystore)에 있어 파일만 빼 가서는 열 수 없다. */
interface Sealer { fun seal(plain: ByteArray): ByteArray; fun open(sealed: ByteArray): ByteArray }

class AesGcmSealer(private val key: () -> SecretKey) : Sealer {
    override fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plain)  // 앞 12바이트는 복호화에 필요한 값(iv)
    }
    override fun open(sealed: ByteArray): ByteArray {
        require(sealed.size > 12) { "녹음 파일이 손상됐어요." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12))
        return cipher.doFinal(sealed, 12, sealed.size - 12)
    }
    companion object {
        private const val ALIAS = "safeloop-task-voice"
        /** 폰 보안 저장소의 열쇠. 없으면 만든다. 앱을 지우면 열쇠도 사라져 남은 파일을 열 수 없다. */
        fun keystore(): AesGcmSealer = AesGcmSealer {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
                generateKey()
            }
        }
        fun deleteKey() { runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) } }
    }
}

/** 녹음을 앱 전용 저장공간에 암호화해서 보관한다. 다른 앱·사진첩·파일 탐색기에서 보이지 않는다. */
class TaskVoiceVault(context: Context, private val sealer: Sealer = AesGcmSealer.keystore()) {
    private val app = context.applicationContext
    private val folder get() = File(app.filesDir, "task-voice").apply { mkdirs() }
    private val prefs = app.getSharedPreferences("task-voice", Context.MODE_PRIVATE)

    private fun readIndex(): List<TaskVoiceNote> = runCatching {
        val array = JSONArray(prefs.getString("notes", "[]"))
        (0 until array.length()).map { array.getJSONObject(it) }.map {
            TaskVoiceNote(it.getString("id"), it.getLong("time"), it.optString("task").takeIf { t -> t.isNotBlank() }, it.getString("owner"), it.optLong("duration"), it.optBoolean("onDevice"))
        }
    }.getOrDefault(emptyList())

    private fun writeIndex(notes: List<TaskVoiceNote>) {
        val array = JSONArray()
        notes.forEach { array.put(JSONObject().put("id", it.id).put("time", it.time).put("task", it.task ?: "").put("owner", it.owner).put("duration", it.durationMs).put("onDevice", it.heardOnDevice)) }
        prefs.edit().putString("notes", array.toString()).commit()
    }

    /** 보관 기간이 지났거나 다른 계정·현장의 기록을 지우고, 지금 주인의 기록만 최신순으로 돌려준다. */
    @Synchronized fun list(owner: String, now: Long = System.currentTimeMillis()): List<TaskVoiceNote> {
        val all = readIndex()
        val expired = expiredTaskVoices(all, owner, now)
        if (expired.isNotEmpty()) {
            expired.forEach { File(folder, "${it.id}.bin").delete() }
            writeIndex(all - expired.toSet())
        }
        return (all - expired.toSet()).sortedByDescending { it.time }
    }

    @Synchronized fun save(pcm: ByteArray, task: String?, owner: String, heardOnDevice: Boolean, now: Long = System.currentTimeMillis()): TaskVoiceNote {
        val note = TaskVoiceNote(UUID.randomUUID().toString(), now, task, owner, pcm.size * 1000L / (TASK_VOICE_RATE * 2), heardOnDevice)
        File(folder, "${note.id}.bin").writeBytes(sealer.seal(pcm))
        writeIndex(readIndex() + note)
        return note
    }

    /** 작업 종류를 나중에 고친 경우. 녹음은 그대로 두고 표시만 바꾼다. */
    @Synchronized fun relabel(id: String, task: String?) { writeIndex(readIndex().map { if (it.id == id) it.copy(task = task) else it }) }

    /** 다시 듣기용으로 잠깐 푼 파일을 만든다. 다 들으면 지운다. */
    fun playable(note: TaskVoiceNote): File {
        val pcm = sealer.open(File(folder, "${note.id}.bin").readBytes())
        val out = File(app.cacheDir, "task-voice-play").apply { deleteRecursively(); mkdirs() }
        return File(out, "${note.id}.wav").apply { writeBytes(wavHeader(pcm.size) + pcm) }
    }

    /** 계정이 바뀌거나 로그아웃할 때 모두 지운다. */
    @Synchronized fun wipe() {
        File(app.filesDir, "task-voice").deleteRecursively()
        File(app.cacheDir, "task-voice-play").deleteRecursively()
        prefs.edit().clear().commit()
    }
}

/** 16kHz, 1채널, 16비트 소리에 붙이는 WAV 머리말. 이게 있어야 폰 재생기로 들을 수 있다. */
internal fun wavHeader(dataSize: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
    put("RIFF".toByteArray()); putInt(36 + dataSize); put("WAVE".toByteArray())
    put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(TASK_VOICE_RATE); putInt(TASK_VOICE_RATE * 2); putShort(2); putShort(16)
    put("data".toByteArray()); putInt(dataSize)
}.array()

/**
 * 폰 안 음성 인식. 인터넷으로 소리를 보내지 않는 인식기만 쓴다.
 * 녹음해 둔 소리를 인식기에 직접 넣는 기능은 Android 13 이상에서만 되므로, 그보다 낮거나 한국어 폰 안 인식이 없으면 쓰지 않는다.
 */
object OnDeviceHearing {
    fun available(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 33 && runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

    /** 녹음한 소리를 폰 안에서 글자로 바꾼다. 실패하거나 15초 안에 끝나지 않으면 빈 목록. 결과는 화면 판단에만 쓰고 저장하지 않는다. */
    fun transcribe(context: Context, pcm: ByteArray, onResult: (List<String>) -> Unit) {
        if (!available(context) || pcm.isEmpty()) { onResult(emptyList()); return }
        val main = Handler(Looper.getMainLooper())
        var done = false
        val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: run { onResult(emptyList()); return }
        val recognizer = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull() ?: run { pipe.forEach { it.close() }; onResult(emptyList()); return }
        fun finish(result: List<String>) {
            if (done) return
            done = true
            runCatching { recognizer.cancel(); recognizer.destroy() }
            pipe.forEach { runCatching { it.close() } }
            onResult(result)
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) = finish(speechCandidates(results))
            override fun onError(error: Int) = finish(emptyList())
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, TASK_VOICE_RATE)
        runCatching { recognizer.startListening(intent) }.onFailure { finish(emptyList()); return }
        // 녹음한 소리를 흘려 넣고 끝을 알린다. 뒤에 1초 조용한 소리를 붙여 말이 끝났음을 알아채게 한다.
        Thread({
            runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(pcm); it.write(ByteArray(TASK_VOICE_RATE * 2)) } }
        }, "task-voice-feed").start()
        main.postDelayed({ finish(emptyList()) }, 15_000)
    }
}
