package com.example.service

import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures permitted media playback (not the microphone) and transcribes it locally with Vosk.
 * Android 10+ and an active user-granted MediaProjection session are required.
 */
class VoskPlaybackTranscriber {
    private val running = AtomicBoolean(false)
    @Volatile private var activeSession: AtomicBoolean? = null
    @Volatile private var worker: ExecutorService? = null
    @Volatile private var audioRecord: AudioRecord? = null

    fun start(
        projection: MediaProjection,
        modelDirectory: File,
        onText: (String, Boolean) -> Unit,
        onError: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            onError("Internal audio transcription requires Android 10 or later.")
            return
        }
        if (!File(modelDirectory, "am/final.mdl").isFile) {
            onError("The offline English speech model is not installed yet.")
            return
        }
        if (!running.compareAndSet(false, true)) return

        val sessionRunning = AtomicBoolean(true)
        activeSession = sessionRunning
        val sessionExecutor = Executors.newSingleThreadExecutor()
        worker = sessionExecutor
        sessionExecutor.execute {
                var model: Model? = null
                var recognizer: Recognizer? = null
                var recorder: AudioRecord? = null
                try {
                    model = Model(modelDirectory.absolutePath)
                    recognizer = Recognizer(model, SAMPLE_RATE.toFloat())

                    val playbackConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
                        .addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(android.media.AudioAttributes.USAGE_GAME)
                        .build()
                    val format = AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                    val minimumBuffer = AudioRecord.getMinBufferSize(
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    )
                    if (minimumBuffer <= 0) {
                        throw IllegalStateException("This device does not support the required playback audio format.")
                    }
                    recorder = AudioRecord.Builder()
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(maxOf(minimumBuffer * 2, SAMPLE_RATE))
                        .setAudioPlaybackCaptureConfig(playbackConfig)
                        .build()
                    audioRecord = recorder
                    if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                        throw IllegalStateException("Android could not initialize internal audio capture.")
                    }
                    recorder.startRecording()
                    if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        throw IllegalStateException("Android did not start internal audio capture.")
                    }

                    val buffer = ByteArray(maxOf(minimumBuffer, 4096))
                    while (sessionRunning.get()) {
                        val count = recorder.read(buffer, 0, buffer.size)
                        if (count > 0) {
                            if (recognizer.acceptWaveForm(buffer, count)) {
                                emitText(recognizer.result, false, onText)
                            } else {
                                emitText(recognizer.partialResult, true, onText)
                            }
                        } else if (count < 0) {
                            throw IllegalStateException("Internal audio capture stopped (code $count).")
                        }
                    }
                    if (recognizer.finalResult.isNotBlank()) {
                        emitText(recognizer.finalResult, false, onText)
                    }
                } catch (error: Exception) {
                    if (sessionRunning.get()) {
                        Log.e(TAG, "Internal playback transcription failed", error)
                        onError(
                            error.message?.takeIf { it.isNotBlank() }
                                ?: "Internal audio could not be captured. The playing app may block playback capture."
                        )
                    } else {
                        // A user stop can interrupt AudioRecord.read(); flush any final
                        // recognized words instead of silently dropping the last phrase.
                        runCatching {
                            recognizer?.let { emitText(it.finalResult, false, onText) }
                        }
                    }
                } finally {
                    sessionRunning.set(false)
                    if (activeSession === sessionRunning) {
                        activeSession = null
                        running.set(false)
                    }
                    if (audioRecord === recorder) audioRecord = null
                    try { recorder?.stop() } catch (_: Exception) { }
                    try { recorder?.release() } catch (_: Exception) { }
                    try { recognizer?.close() } catch (_: Exception) { }
                    try { model?.close() } catch (_: Exception) { }
                    sessionExecutor.shutdown()
                    if (worker === sessionExecutor) worker = null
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
        // stop() unblocks AudioRecord.read(); the worker owns release() in its finally
        // block, avoiding concurrent/double release of the native recorder.
        try { recorder?.stop() } catch (_: Exception) { }
        val executor = worker
        worker = null
        executor?.shutdownNow()
    }

    private fun emitText(json: String, partial: Boolean, onText: (String, Boolean) -> Unit) {
        val key = if (partial) "partial" else "text"
        val text = runCatching { JSONObject(json).optString(key) }.getOrDefault("")
        if (text.isNotBlank()) onText(text, partial)
    }

    companion object {
        private const val TAG = "VoskPlaybackTranscriber"
        private const val SAMPLE_RATE = 16_000
    }
}
