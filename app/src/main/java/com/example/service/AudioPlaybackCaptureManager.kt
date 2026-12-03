package com.example.service

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures playback audio from apps that permit Android playback capture.
 *
 * This is intentionally a PCM source only. It does not perform speech recognition or upload
 * audio. A caller must explicitly choose a processing path and handle the chunks in memory.
 *
 * Android limits playback capture to eligible usages and apps that do not opt out. It is not
 * a general phone-call recorder and cannot capture protected/DRM audio.
 */
class AudioPlaybackCaptureManager {

    companion object {
        private const val TAG = "AudioPlaybackCapture"
        const val SAMPLE_RATE_HZ = 16_000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val CHUNK_BYTES = 3_200 // 100 ms at 16 kHz, mono, PCM16
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    @Volatile private var audioRecord: AudioRecord? = null
    @Volatile private var captureJob: Job? = null

    val isCapturing: Boolean
        get() = running.get()

    /**
     * Start capturing eligible playback streams.
     *
     * @param projection the active user-approved MediaProjection already owned by the service.
     * @param onPcmChunk receives a short-lived PCM16 chunk; copy it if it must outlive this call.
     * @param onError receives a human-readable failure message.
     */
    fun start(
        projection: MediaProjection,
        onPcmChunk: (ByteArray, Int) -> Unit,
        onError: (String) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            onError("Internal app-audio capture requires Android 10 or later. Use microphone mode instead.")
            return
        }
        if (!running.compareAndSet(false, true)) return

        captureJob = scope.launch {
            var recorder: AudioRecord? = null
            try {
                val minBuffer = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE_HZ,
                    CHANNEL_CONFIG,
                    ENCODING
                )
                if (minBuffer <= 0) {
                    throw IllegalStateException("Android could not allocate an audio capture buffer.")
                }

                val captureConfig = android.media.AudioPlaybackCaptureConfiguration
                    .Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()

                val format = AudioFormat.Builder()
                    .setEncoding(ENCODING)
                    .setSampleRate(SAMPLE_RATE_HZ)
                    .setChannelMask(CHANNEL_CONFIG)
                    .build()

                recorder = AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(maxOf(minBuffer * 2, CHUNK_BYTES * 2))
                    .setAudioPlaybackCaptureConfig(captureConfig)
                    .build()

                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("Android could not initialize playback audio capture.")
                }

                audioRecord = recorder
                recorder.startRecording()
                val chunk = ByteArray(CHUNK_BYTES)

                while (isActive && running.get()) {
                    val count = recorder.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                    when {
                        count > 0 -> onPcmChunk(chunk, count)
                        count == AudioRecord.ERROR_DEAD_OBJECT ->
                            throw IllegalStateException("The Android audio capture session ended. Start it again.")
                        count == AudioRecord.ERROR_INVALID_OPERATION ->
                            throw IllegalStateException("Android rejected the playback capture request. The source app may not allow capture.")
                        count < 0 ->
                            throw IllegalStateException("Playback audio capture failed (code $count).")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: SecurityException) {
                Log.w(TAG, "Playback capture permission or policy blocked capture", error)
                onError("Android blocked internal audio capture. Check microphone and screen-capture permission, or use microphone mode.")
            } catch (error: Exception) {
                Log.e(TAG, "Playback capture stopped", error)
                onError(error.message ?: "Internal audio capture could not start.")
            } finally {
                running.set(false)
                audioRecord = null
                try {
                    recorder?.let {
                        if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) it.stop()
                        it.release()
                    }
                } catch (releaseError: Exception) {
                    Log.w(TAG, "Error releasing playback recorder", releaseError)
                }
            }
        }
    }

    fun stop() {
        running.set(false)
        try {
            audioRecord?.let {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) it.stop()
            }
        } catch (error: Exception) {
            Log.w(TAG, "Error stopping playback capture", error)
        }
        captureJob?.cancel()
        captureJob = null
    }

    fun destroy() {
        stop()
        scope.cancel()
    }
}
