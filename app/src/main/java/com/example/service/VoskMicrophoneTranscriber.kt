package com.example.service

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.PowerManager
import android.util.Log
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Long-running on-device microphone transcription.
 * AudioRecord feeds Vosk directly, avoiding SpeechRecognizer's short request/timeout cycles.
 */
class VoskMicrophoneTranscriber(private val context: Context) {
    private val running = AtomicBoolean(false)
    @Volatile private var activeSession: AtomicBoolean? = null
    @Volatile private var worker: ExecutorService? = null
    @Volatile private var audioRecord: AudioRecord? = null

    fun start(
        modelDirectory: File,
        onText: (String, Boolean) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!File(modelDirectory, "am/final.mdl").isFile) {
            onError("The offline English speech model is not installed yet.")
            return
        }
        if (!running.compareAndSet(false, true)) return

        val session = AtomicBoolean(true)
        activeSession = session
        val executor = Executors.newSingleThreadExecutor()
        worker = executor
        executor.execute {
            var model: Model? = null
            var recognizer: Recognizer? = null
            var recorder: AudioRecord? = null
            var wakeLock: PowerManager.WakeLock? = null
            try {
                model = Model(modelDirectory.absolutePath)
                recognizer = Recognizer(model, SAMPLE_RATE.toFloat())
                val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AskScreenAI:ContinuousTranscription").apply {
                    setReferenceCounted(false)
                    acquire()
                }
                val minBuffer = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuffer <= 0) {
                    throw IllegalStateException("This device does not support the required microphone audio format.")
                }
                recorder = AudioRecord(
                    // Android's speech-recognition preset may provide cleaner speech input than the generic microphone preset.
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuffer * 2, SAMPLE_RATE)
                )
                audioRecord = recorder
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("Android could not initialize microphone recording.")
                }
                recorder.startRecording()
                if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IllegalStateException("Android could not start microphone recording.")
                }

                val buffer = ByteArray(maxOf(minBuffer, 4096))
                while (session.get()) {
                    val count = recorder.read(buffer, 0, buffer.size)
                    if (count > 0) {
                        if (recognizer.acceptWaveForm(buffer, count)) {
                            emit(recognizer.result, false, onText)
                        } else {
                            emit(recognizer.partialResult, true, onText)
                        }
                    } else if (count < 0) {
                        throw IllegalStateException("Microphone capture stopped (code $count).")
                    }
                }
                runCatching { emit(recognizer.finalResult, false, onText) }
            } catch (error: Exception) {
                if (session.get()) {
                    Log.e(TAG, "Continuous microphone transcription failed", error)
                    onError(error.message?.takeIf { it.isNotBlank() }
                        ?: "Microphone transcription stopped unexpectedly.")
                } else {
                    runCatching { recognizer?.let { emit(it.finalResult, false, onText) } }
                }
            } finally {
                session.set(false)
                if (activeSession === session) {
                    activeSession = null
                    running.set(false)
                }
                if (audioRecord === recorder) audioRecord = null
                try { recorder?.stop() } catch (_: Exception) { }
                try { recorder?.release() } catch (_: Exception) { }
                try { recognizer?.close() } catch (_: Exception) { }
                try { model?.close() } catch (_: Exception) { }
                try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) { }
                executor.shutdown()
                if (worker === executor) worker = null
            }
        }
    }

    @Synchronized
    fun stop() {
        activeSession?.set(false)
        activeSession = null
        running.set(false)
        val recorder = audioRecord
        audioRecord = null
        try { recorder?.stop() } catch (_: Exception) { }
        val executor = worker
        worker = null
        executor?.shutdownNow()
    }

    fun isRunning(): Boolean = running.get()

    private fun emit(json: String, partial: Boolean, callback: (String, Boolean) -> Unit) {
        val key = if (partial) "partial" else "text"
        val text = runCatching { JSONObject(json).optString(key) }.getOrDefault("")
        if (text.isNotBlank()) callback(text, partial)
    }

    companion object {
        private const val TAG = "VoskMicrophoneTranscriber"
        private const val SAMPLE_RATE = 16_000
    }
}
