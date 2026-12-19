package com.example.data.repository

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.example.data.local.AppDatabase
import com.example.data.local.HistoryDao
import com.example.data.local.HistoryEntity
import com.example.data.local.PreferencesManager
import com.example.data.model.ChatMessage
import com.example.data.model.MediaItem
import com.example.data.model.QueryType
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

private const val TAG = "AskScreenRepository"

class AskScreenRepository(private val context: Context) {
    private fun openSubscriptionCheckout(feature: String) {
        runCatching {
            context.startActivity(
                Intent(context, com.example.MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("open_subscription_checkout", true)
                    putExtra("subscription_feature", feature)
                }
            )
        }.onFailure { Log.w(TAG, "Could not open subscription checkout", it) }
    }

    private val prefs = PreferencesManager(context)
    private val db = AppDatabase.getDatabase(context)
    private val historyDao: HistoryDao = db.historyDao()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(35, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    val allHistory: Flow<List<HistoryEntity>> = historyDao.getAllHistory()

    fun searchHistory(query: String): Flow<List<HistoryEntity>> = historyDao.searchHistory(query)

    suspend fun deleteHistory(item: HistoryEntity) = historyDao.deleteHistory(item)

    suspend fun clearHistory() = historyDao.clearAllHistory()

    /**
     * Send AI requests only through the authenticated Netlify backend.
     */
    suspend fun askScreenAi(
        prompt: String,
        queryType: QueryType,
        images: List<Bitmap> = emptyList(),
        audioBase64: String? = null,
        audioMimeType: String? = null,
        files: List<MediaItem> = emptyList(),
        chatHistory: List<ChatMessage> = emptyList(),
        includeUploadedCv: Boolean = true
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val selectedModel = prefs.geminiModel.ifEmpty { "gemini-3.8-flash" }
            val user = FirebaseAuth.getInstance().currentUser
                ?: throw Exception("SIGN_IN_REQUIRED: Open the Account tab and sign in before using AskScreen AI.")
            prefs.refreshBackendUrl()
            val backendUrl = prefs.backendUrl.trim()
            val requestFiles = files.toMutableList()
            var cvAttached = false
            val cvRelevant = Regex("cv|résumé|resume|job|interview|experience|qualification|employment", RegexOption.IGNORE_CASE).containsMatchIn(prompt)
            if (includeUploadedCv && prefs.isSpecificTaskEnabled && prefs.cvDocumentUri.isNotBlank() && cvRelevant) {
                val cvUri = android.net.Uri.parse(prefs.cvDocumentUri)
                val cvBytes = context.contentResolver.openInputStream(cvUri)?.use { it.readBytes() }
                    ?: throw Exception("Your saved CV could not be opened. Please reselect it in Settings > CV & Résumé.")
                if (cvBytes.size > 10 * 1024 * 1024) {
                    throw Exception("Your saved CV is larger than 10 MB. Please select a smaller document.")
                }
                val cvDisplayName = context.contentResolver.query(
                    cvUri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: "saved-user-cv"
                val cvExtension = cvDisplayName.substringAfterLast('.', "").lowercase()
                val reportedMime = context.contentResolver.getType(cvUri)?.lowercase().orEmpty()
                val docxMime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                val originalCvMimeType = when {
                    reportedMime == docxMime || cvExtension == "docx" -> docxMime
                    reportedMime.isNotBlank() && reportedMime != "application/octet-stream" -> reportedMime
                    cvExtension == "pdf" -> "application/pdf"
                    cvExtension == "txt" -> "text/plain"
                    else -> reportedMime.ifBlank { "application/octet-stream" }
                }
                val cvMimeType: String
                val cvPayloadBytes: ByteArray
                if (originalCvMimeType == docxMime) {
                    cvMimeType = "text/plain"
                    cvPayloadBytes = extractDocxText(cvBytes).toByteArray(Charsets.UTF_8)
                } else {
                    if (originalCvMimeType !in setOf("application/pdf", "text/plain")) {
                        throw Exception("Unsupported CV file. Please upload a PDF, DOCX or TXT document.")
                    }
                    cvMimeType = originalCvMimeType
                    cvPayloadBytes = cvBytes
                }
                if (cvPayloadBytes.isEmpty()) throw Exception("The selected CV contains no readable text.")
                requestFiles.add(MediaItem(
                    mimeType = cvMimeType,
                    base64Data = Base64.encodeToString(cvPayloadBytes, Base64.NO_WRAP),
                    fileName = cvDisplayName
                ))
                cvAttached = true
            }
            val contextualPrompt = buildString {
                append(prompt)
                append("\n\n[DOM ASK AI RESPONSE RULES]")
                append("\nPreserve exactly what the speaker said, including names, pronouns, gender and meaning. Never change a boy into a girl or a girl into a boy, and never invent words or facts.")
                append(if (prefs.isFeasibleMode) "\nMode: FEASIBLE. Give realistic, achievable steps and state genuine limitations." else "\nMode: INFEASIBLE. Assess what cannot be done under the stated conditions and explain why honestly; never pretend it is possible.")
                if (prefs.isClassMode) append("\nClass Mode: answer in the context of classroom learning and follow the teacher's or task's actual instructions.")
                if (prefs.isSpecificTaskEnabled && prefs.specificTaskInstructions.isNotBlank()) {
                    append("\nSpecific Task instructions (must follow): ").append(prefs.specificTaskInstructions)
                }
                if (cvAttached) append("\nThe user's CV is attached. Use it as the source of truth for qualifications and experience; do not invent or alter personal history.")
            }
            if (backendUrl.isBlank() || !backendUrl.startsWith("https://")) {
                throw Exception("BACKEND_UNAVAILABLE: AskScreen could not load its central server configuration. Please try again.")
            }
            val answerText = callCustomBackend(
                backendUrl = backendUrl, prompt = contextualPrompt, model = selectedModel,
                queryType = queryType, images = images, audioBase64 = audioBase64,
                audioMimeType = audioMimeType, files = requestFiles, chatHistory = chatHistory,
                idToken = user.getIdToken(false).await().token
                    ?: throw Exception("Could not verify your account. Please sign in again.")
            )
            val modelUsed = selectedModel

            // Save to local database if history is enabled
            if (prefs.isPermanentHistoryEnabled) {
                var thumbnailPath: String? = null
                if (images.isNotEmpty()) {
                    thumbnailPath = saveThumbnailLocally(images.first())
                }
                historyDao.insertHistory(
                    HistoryEntity(
                        queryType = queryType.name,
                        questionText = prompt,
                        answerText = answerText,
                        thumbnailUri = thumbnailPath,
                        modelName = modelUsed
                    )
                )
            }

            Result.success(answerText)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "AI generation timed out", e)
            Result.failure(Exception("Generation timed out after 60 seconds. Please try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error asking AI", e)
            Result.failure(e)
        }
    }

    /** Reserve one lifetime transcription use without invoking an AI provider. */
    suspend fun recordTranscriptionUse(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val user = FirebaseAuth.getInstance().currentUser
                ?: throw Exception("SIGN_IN_REQUIRED: Open the Account tab and sign in before using transcription.")
            prefs.refreshBackendUrl()
            val configuredUrl = prefs.backendUrl.trim()
            if (configuredUrl.isBlank() || !configuredUrl.startsWith("https://")) {
                throw Exception("BACKEND_UNAVAILABLE: AskScreen could not load its central server configuration. Please try again.")
            }
            val endpoint = configuredUrl.replace(Regex("/ask-screen/?$"), "/record-transcription")
            if (endpoint == configuredUrl) {
                throw Exception("BACKEND_URL_INVALID: The configured URL must end with /ask-screen.")
            }
            val token = user.getIdToken(false).await().token
                ?: throw Exception("Could not verify your account. Please sign in again.")
            val request = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $token")
                .post("{}".toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val json = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
                    when {
                        json.optString("code") == "SUBSCRIPTION_REQUIRED" -> {
                            openSubscriptionCheckout("transcription")
                            throw Exception("SUBSCRIPTION_REQUIRED:transcription")
                        }
                        response.code == 401 ->
                            throw Exception("SIGN_IN_REQUIRED: Please sign in again from the Account tab.")
                        else -> throw Exception(json.optString("error").ifBlank {
                            "Transcription usage could not be verified. Please try again."
                        })
                    }
                }
                val json = JSONObject(body)
                if (!json.optBoolean("success", false)) {
                    throw Exception(json.optString("error").ifBlank { "Transcription usage could not be verified." })
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Could not reserve transcription use", e)
            Result.failure(e)
        }
    }

    /** Extract readable paragraphs from a DOCX container before sending it as supported plain text. */
    private fun extractDocxText(docxBytes: ByteArray): String {
        val zip = java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(docxBytes))
        zip.use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                if (entry.name == "word/document.xml") {
                    val xml = input.readBytes().toString(Charsets.UTF_8)
                    return xml
                        .replace(Regex("</w:p>"), "\n")
                        .replace(Regex("<[^>]+>"), " ")
                        .replace("&amp;", "&")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .replace("&quot;", "\"")
                        .replace("&apos;", "'")
                        .replace(Regex("[ \\t]+"), " ")
                        .trim()
                }
                input.closeEntry()
            }
        }
        throw Exception("The selected Word CV could not be read. Please save it as PDF or TXT and upload again.")
    }

    /**
     * Fallback for custom Netlify backend if configured.
     */
    private fun callCustomBackend(
        backendUrl: String,
        prompt: String,
        model: String,
        queryType: QueryType,
        images: List<Bitmap>,
        audioBase64: String?,
        audioMimeType: String?,
        files: List<MediaItem>,
        chatHistory: List<ChatMessage>,
        idToken: String?
    ): String {
        val rootJson = JSONObject()
        rootJson.put("prompt", prompt)
        rootJson.put("model", model)
        rootJson.put("queryType", queryType.name)

        val imagesArray = JSONArray()
        for (img in images) {
            val stream = ByteArrayOutputStream()
            val scaled = scaleBitmapIfNeeded(img, 1440)
            scaled.compress(Bitmap.CompressFormat.JPEG, 82, stream)
            val base64 = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
            val item = JSONObject()
            item.put("mimeType", "image/jpeg")
            item.put("data", base64)
            imagesArray.put(item)
        }
        rootJson.put("images", imagesArray)

        if (!audioBase64.isNullOrEmpty() && !audioMimeType.isNullOrEmpty()) {
            val audioObj = JSONObject()
            audioObj.put("mimeType", audioMimeType)
            audioObj.put("data", audioBase64)
            rootJson.put("audio", audioObj)
        }

        val filesArray = JSONArray()
        for (f in files) {
            val item = JSONObject()
            item.put("mimeType", f.mimeType)
            item.put("data", f.base64Data)
            filesArray.put(item)
        }
        rootJson.put("files", filesArray)

        val historyArray = JSONArray()
        for (h in chatHistory.takeLast(6)) {
            val item = JSONObject()
            item.put("role", if (h.role == "model") "model" else "user")
            item.put("text", h.text)
            historyArray.put(item)
        }
        rootJson.put("history", historyArray)

        val requestBody = rootJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(backendUrl)
            .header("Authorization", "Bearer ${idToken.orEmpty()}")
            .post(requestBody)
            .build()

        httpClient.newCall(request).execute().use { response ->
            val responseBody = response.body?.string().orEmpty()

            if (!response.isSuccessful) {
                val errorJson = try { JSONObject(responseBody) } catch (_: Exception) { JSONObject() }
                val serverMsg = errorJson.optString("error", "")
                if (errorJson.optString("code") == "SUBSCRIPTION_REQUIRED") {
                    val feature = errorJson.optString("feature").ifBlank { "screen" }
                    openSubscriptionCheckout(feature)
                    throw Exception("SUBSCRIPTION_REQUIRED:$feature")
                }
                if (response.code == 401) throw Exception("SIGN_IN_REQUIRED: Please sign in again from the Account tab.")
                val errorCode = errorJson.optString("code", "")
                val requestId = response.header("X-Request-Id").orEmpty()
                if (response.code == 429 || errorCode == "RATE_LIMITED") {
                    val retryAfter = response.header("Retry-After")
                        ?.toLongOrNull()
                        ?: errorJson.optLong("retryAfterSeconds", 60L)
                    throw Exception("RATE_LIMITED:${retryAfter.coerceAtLeast(1)}")
                }
                val providerFailures = errorJson.optJSONArray("providerFailures")
                val providerDiagnostic = if (providerFailures != null && providerFailures.length() > 0) {
                    (0 until providerFailures.length()).mapNotNull { index ->
                        providerFailures.optJSONObject(index)?.let { failure ->
                            val provider = failure.optString("provider").ifBlank { "Provider" }
                            val status = failure.optString("status").ifBlank { "unknown error" }
                            val category = failure.optString("category")
                            provider + ": " + status + if (category.isNotBlank()) " (" + category + ")" else ""
                        }
                    }.distinct().joinToString("; ").take(500)
                } else ""
                val diagnostic = buildString {
                    if (requestId.isNotBlank()) append(" Request ID: ").append(requestId).append(".")
                    if (providerDiagnostic.isNotBlank()) append(" Provider attempts: ").append(providerDiagnostic).append(".")
                }
                throw Exception(
                    "Backend error (${response.code}): " +
                        serverMsg.ifBlank { "The server could not complete the request." } + diagnostic
                )
            }

            val json = JSONObject(responseBody)
            if (json.optBoolean("success", false)) {
                return json.optString("answer", "No answer received.")
            } else {
                val error = json.optString("error", "Unknown backend error")
                throw Exception(error)
            }
        }
    }

    private fun scaleBitmapIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= maxDim && height <= maxDim) return bitmap
        val ratio = width.toFloat() / height.toFloat()
        val targetWidth: Int
        val targetHeight: Int
        if (width > height) {
            targetWidth = maxDim
            targetHeight = (maxDim / ratio).toInt()
        } else {
            targetHeight = maxDim
            targetWidth = (maxDim * ratio).toInt()
        }
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
    }

    private fun saveThumbnailLocally(bitmap: Bitmap): String? {
        return try {
            val thumbDir = File(context.filesDir, "thumbnails")
            if (!thumbDir.exists()) thumbDir.mkdirs()
            val file = File(thumbDir, "thumb_${System.currentTimeMillis()}.jpg")
            val thumb = Bitmap.createScaledBitmap(bitmap, 200, (200f * bitmap.height / bitmap.width).toInt(), true)
            val fos = FileOutputStream(file)
            thumb.compress(Bitmap.CompressFormat.JPEG, 75, fos)
            fos.flush()
            fos.close()
            file.absolutePath
        } catch (e: Exception) {
            null
        }
    }
}
