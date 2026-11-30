package com.example.service

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Installs the small English Vosk model into app-private storage.
 *
 * The model is downloaded only when the user explicitly starts offline transcription.
 * After installation, transcription works without a network connection.
 */
class VoskOfflineModelManager(context: Context) {
    private val appContext = context.applicationContext
    private val modelDirectory = File(appContext.filesDir, "speech-models/vosk-model-small-en-us-0.15")

    fun isModelInstalled(): Boolean =
        File(modelDirectory, "am/final.mdl").isFile &&
            File(modelDirectory, "conf/model.conf").isFile

    suspend fun ensureModel(
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        if (isModelInstalled()) return@withContext modelDirectory

        val parent = modelDirectory.parentFile
            ?: throw IllegalStateException("Unable to access app storage for the speech model.")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IllegalStateException("Unable to create speech model storage.")
        }

        val archive = File(parent, "vosk-model-small-en-us-0.15.zip.part")
        val staging = File(parent, "vosk-model-small-en-us-0.15.installing")
        archive.delete()
        staging.deleteRecursively()

        val connection = (URL(MODEL_ARCHIVE_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            requestMethod = "GET"
            instanceFollowRedirects = true
        }

        try {
            connection.connect()
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Speech model download failed (HTTP ${connection.responseCode}).")
            }
            val total = connection.contentLengthLong
            BufferedInputStream(connection.inputStream).use { input ->
                FileOutputStream(archive).use { output ->
                    if (total > MAX_ARCHIVE_BYTES) {
                        throw IllegalStateException("The speech model archive is larger than the allowed download limit.")
                    }
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var downloaded = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        downloaded += count
                        if (downloaded > MAX_ARCHIVE_BYTES) {
                            throw IllegalStateException("The speech model download exceeded the 100 MB safety limit.")
                        }
                        output.write(buffer, 0, count)
                        onProgress(downloaded, total)
                    }
                    output.fd.sync()
                }
            }
        } finally {
            connection.disconnect()
        }

        if (!staging.mkdirs()) {
            archive.delete()
            throw IllegalStateException("Unable to prepare speech model installation.")
        }

        try {
            var extractedBytes = 0L
            var extractedEntries = 0
            ZipInputStream(archive.inputStream().buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    extractedEntries += 1
                    if (extractedEntries > MAX_ARCHIVE_ENTRIES) {
                        throw IllegalStateException("The speech model archive contains too many files.")
                    }
                    val destination = File(staging, entry.name).canonicalFile
                    val root = staging.canonicalFile
                    if (destination != root && !destination.path.startsWith(root.path + File.separator)) {
                        throw IllegalStateException("The speech model archive contains an invalid path.")
                    }
                    if (entry.isDirectory) {
                        destination.mkdirs()
                    } else {
                        destination.parentFile?.mkdirs()
                        FileOutputStream(destination).use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                extractedBytes += count
                                if (extractedBytes > MAX_EXTRACTED_BYTES) {
                                    throw IllegalStateException("The extracted speech model exceeded the 250 MB safety limit.")
                                }
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }

            val extractedModel = File(staging, "vosk-model-small-en-us-0.15")
            if (!File(extractedModel, "am/final.mdl").isFile ||
                !File(extractedModel, "conf/model.conf").isFile
            ) {
                throw IllegalStateException("The downloaded speech model is incomplete.")
            }

            modelDirectory.deleteRecursively()
            if (!extractedModel.renameTo(modelDirectory)) {
                throw IllegalStateException("Unable to finish installing the speech model.")
            }
            modelDirectory
        } catch (error: Exception) {
            staging.deleteRecursively()
            throw error
        } finally {
            archive.delete()
            staging.deleteRecursively()
        }
    }

    companion object {
        // Vosk small English model; download is user-triggered and stored privately.
        private const val MAX_ARCHIVE_BYTES = 100L * 1024L * 1024L
        private const val MAX_EXTRACTED_BYTES = 250L * 1024L * 1024L
        private const val MAX_ARCHIVE_ENTRIES = 10_000

        const val MODEL_ARCHIVE_URL =
            "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
    }
}
