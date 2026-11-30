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
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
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

    /**
     * Applies the user's saved task instructions consistently to every AI request.
     * Normal AI remains unchanged unless Specific Task Mode is explicitly enabled.
     */
    private fun applySpecificTaskMode(prompt: String): String {
        if (!prefs.isSpecificTaskModeEnabled) return prompt

        val taskName = prefs.specificTaskName.trim()
        val instructions = prefs.specificTaskInstructions.trim()
        val isInterviewPractice = taskName.contains("interview", ignoreCase = true)
        // A transcript-answer action must apply the saved interview/task instructions to
        // the detected question, not restart the separate practice-interview sequence.
        val isTranscriptAnswer = prompt.startsWith("TASK_AWARE_TRANSCRIPT_ANSWER:")

        val taskContext = buildString {
            append("SPECIFIC TASK MODE IS ENABLED. Treat the following as the user's task context for this request. ")
            append("Apply it consistently to the current question and relevant follow-ups. ")
            append("Do not ignore the task instructions; do not invent platform rules or claim actions you did not perform. ")
            if (taskName.isNotBlank()) append("\nTASK OR SUBJECT: ").append(taskName)
            if (instructions.isNotBlank()) append("\nUSER'S TASK INSTRUCTIONS:\n").append(instructions)
            if (isInterviewPractice && !isTranscriptAnswer) {
                append("\nINTERVIEW PRACTICE FLOW: Conduct a realistic practice interview one question at a time. ")
                append("If the conversation has not started, ask only the first relevant interview question. ")
                append("After the user answers, assess that answer against the supplied instructions, give concise constructive feedback, ")
                append("and then ask exactly one next interview question. Wait for the user's response before continuing. ")
                append("Do not list several interview questions together or answer on the user's behalf.")
            }
            append("\nIf the task instructions do not apply to the current request, answer the request normally without forcing an unrelated format.")
            append("\n\nCURRENT USER REQUEST:\n")
            append(prompt)
        }
        return taskContext
    }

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
        chatHistory: List<ChatMessage> = emptyList()
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val selectedModel = prefs.geminiModel.ifEmpty { "gemini-3.8-flash" }
            val user = FirebaseAuth.getInstance().currentUser
                ?: throw Exception("SIGN_IN_REQUIRED: Open the Account tab and sign in before using AskScreen AI.")
            prefs.refreshBackendUrl()
            val backendUrl = prefs.backendUrl.trim()
            if (backendUrl.isBlank() || !backendUrl.startsWith("https://")) {
                throw Exception("BACKEND_UNAVAILABLE: AskScreen could not load its central server configuration. Please try again.")
            }
            val requestPrompt = applySpecificTaskMode(prompt) + if (prefs.isSpecificTaskModeEnabled && prefs.cvFileName.isNotBlank()) {
                "\\n\\nCV REFERENCE: The attached file is the user's own CV/resume. Use it as the source of truth for the user's education, skills, work history, achievements and qualifications when relevant. Tailor answers to the current task and question. Never invent experience, dates, credentials, employers or achievements that are not present in the CV. If a needed detail is absent, do not fabricate it."
            } else ""
            val cvFile = if (prefs.isSpecificTaskModeEnabled && prefs.cvFileName.isNotBlank()) {
                val storedCv = File(context.filesDir, "user-cv-reference")
                if (storedCv.isFile && storedCv.length() in 1..(10L * 1024L * 1024L)) {
                    val rawCv = storedCv.readBytes()
                    val declaredMime = prefs.cvMimeType.ifBlank { "application/octet-stream" }
                    val cvPayload = if (declaredMime.contains("wordprocessingml")) {
                        val documentXml = ZipInputStream(ByteArrayInputStream(rawCv)).use { zip ->
                            var xml = ""
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                if (entry.name == "word/document.xml") {
                                    xml = zip.readBytes().toString(Charsets.UTF_8)
                                    break
                                }
                            }
                            xml
                        }
                        val readableText = android.text.Html.fromHtml(
                            documentXml.replace(Regex("<w:tab[^>]*/>|</w:p>|</w:tr>"), " ")
                                .replace(Regex("<[^>]+>"), " "),
                            android.text.Html.FROM_HTML_MODE_LEGACY
                        ).toString().replace(Regex("\\s+"), " ").trim()
                        MediaItem(
                            mimeType = "text/plain",
                            base64Data = Base64.encodeToString(readableText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP),
                            fileName = prefs.cvFileName
                        )
                    } else {
                        MediaItem(
                            mimeType = declaredMime,
                            base64Data = Base64.encodeToString(rawCv, Base64.NO_WRAP),
                            fileName = prefs.cvFileName
                        )
                    }
                    listOf(cvPayload)
                } else emptyList()
            } else emptyList()
            val requestFiles = files + cvFile
            val answerText = callCustomBackend(
                backendUrl = backendUrl, prompt = requestPrompt, model = selectedModel,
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
                val diagnostic = if (requestId.isNotBlank()) " (Request ID: $requestId)" else ""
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
