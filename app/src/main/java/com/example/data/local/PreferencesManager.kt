package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.data.model.WindowSizePreset
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class PreferencesManager(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("askscreen_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_BUBBLE_SIZE = "bubble_size" // 48, 60, 72 dp
        private const val KEY_BUBBLE_OPACITY = "bubble_opacity" // 40 to 100
        private const val KEY_BUBBLE_POS_X = "bubble_pos_x"
        private const val KEY_BUBBLE_POS_Y = "bubble_pos_y"
        private const val KEY_ASSISTANT_ENABLED = "assistant_enabled"
        private const val KEY_BACKEND_URL = "backend_url"
        private const val KEY_API_KEY_OVERRIDE = "api_key_override"
        private const val KEY_GEMINI_MODEL = "gemini_model"
        private const val KEY_WINDOW_PRESET = "window_preset"
        private const val KEY_WINDOW_POS_X = "window_pos_x"
        private const val KEY_WINDOW_POS_Y = "window_pos_y"
        private const val KEY_WINDOW_WIDTH = "window_width"
        private const val KEY_WINDOW_HEIGHT = "window_height"
        private const val KEY_TEXT_SIZE_SCALE = "text_size_scale"
        private const val KEY_TTS_ENABLED = "tts_enabled"
        private const val KEY_TTS_SPEED = "tts_speed"
        private const val KEY_PERMANENT_HISTORY = "permanent_history"
        private const val KEY_AUTO_SUBMIT = "auto_submit_practice"
        private const val KEY_AUTO_MONITOR_INTERVAL = "auto_monitor_interval_ms"
        private const val KEY_AUDIO_LANGUAGE_TAG = "audio_language_tag"
        private const val KEY_CLASSROOM_PRIVACY_MODE = "classroom_privacy_mode"
        private const val KEY_FEASIBLE_MODE = "feasible_mode"
        private const val KEY_CLASS_MODE = "class_mode"
        private const val KEY_SPECIFIC_TASK_ENABLED = "specific_task_enabled"
        private const val KEY_SPECIFIC_TASK_TEXT = "specific_task_text"
        private const val KEY_CV_DOCUMENT_URI = "cv_document_uri"
        private const val KEY_CAPILO_CV_TEXT = "capilo_cv_text"
        private const val KEY_INTERFACE_VISIBLE = "interface_visible"
        private const val ADMIN_SESSION_KEY_ALIAS = "askscreen_admin_session_aes"
        private const val ADMIN_SESSION_IV = "admin_session_iv"
        private const val ADMIN_SESSION_CIPHERTEXT = "admin_session_ciphertext"
        private val adminSessionLock = Any()
        const val DEFAULT_BACKEND_URL = "https://domaskscreenai.netlify.app/.netlify/functions/ask-screen"
        const val BOOTSTRAP_ADMIN_SETTINGS_URL = "https://domaskscreenai.netlify.app/.netlify/functions/admin-settings"
    }

    /** Stores only the administrator bearer session, encrypted with an Android Keystore AES-GCM key. */
    private val adminSessionPrefs: SharedPreferences =
        context.getSharedPreferences("askscreen_admin_secure", Context.MODE_PRIVATE)

    var adminSessionToken: String
        get() = synchronized(adminSessionLock) {
            try {
                val ivText = adminSessionPrefs.getString(ADMIN_SESSION_IV, null) ?: return@synchronized ""
                val cipherText = adminSessionPrefs.getString(ADMIN_SESSION_CIPHERTEXT, null) ?: return@synchronized ""
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateAdminSessionKey(), GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP)))
                String(cipher.doFinal(Base64.decode(cipherText, Base64.NO_WRAP)), Charsets.UTF_8)
            } catch (_: Exception) {
                adminSessionPrefs.edit().clear().commit()
                ""
            }
        }
        set(value) = synchronized(adminSessionLock) {
            if (value.isBlank()) {
                adminSessionPrefs.edit().clear().commit()
            } else {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAdminSessionKey())
                val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
                val saved = adminSessionPrefs.edit()
                    .putString(ADMIN_SESSION_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                    .putString(ADMIN_SESSION_CIPHERTEXT, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                    .commit()
                if (!saved) throw IllegalStateException("Could not securely save the administrator session.")
            }
            Unit
        }

    fun clearAdminSessionToken() { adminSessionToken = "" }

    private fun getOrCreateAdminSessionKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(ADMIN_SESSION_KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ADMIN_SESSION_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private val _assistantEnabledFlow = MutableStateFlow(isAssistantEnabled)
    val assistantEnabledFlow: StateFlow<Boolean> = _assistantEnabledFlow
    private val _feasibleModeFlow = MutableStateFlow(prefs.getBoolean(KEY_FEASIBLE_MODE, true))
    val feasibleModeFlow: StateFlow<Boolean> = _feasibleModeFlow
    private val _classModeFlow = MutableStateFlow(prefs.getBoolean(KEY_CLASS_MODE, false))
    val classModeFlow: StateFlow<Boolean> = _classModeFlow
    private val _specificTaskEnabledFlow = MutableStateFlow(prefs.getBoolean(KEY_SPECIFIC_TASK_ENABLED, false))
    val specificTaskEnabledFlow: StateFlow<Boolean> = _specificTaskEnabledFlow
    private val _specificTaskInstructionsFlow = MutableStateFlow(prefs.getString(KEY_SPECIFIC_TASK_TEXT, "") ?: "")
    val specificTaskInstructionsFlow: StateFlow<String> = _specificTaskInstructionsFlow
    private val _interfaceVisibleFlow = MutableStateFlow(prefs.getBoolean(KEY_INTERFACE_VISIBLE, true))
    val interfaceVisibleFlow: StateFlow<Boolean> = _interfaceVisibleFlow

    var isAssistantEnabled: Boolean
        get() = prefs.getBoolean(KEY_ASSISTANT_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ASSISTANT_ENABLED, value).apply()
            _assistantEnabledFlow.value = value
        }

    var bubbleSizeDp: Int
        get() = prefs.getInt(KEY_BUBBLE_SIZE, 60) // default 60dp Medium
        set(value) = prefs.edit().putInt(KEY_BUBBLE_SIZE, value).apply()

    var bubbleOpacityPercent: Int
        get() = prefs.getInt(KEY_BUBBLE_OPACITY, 90) // default 90%
        set(value) = prefs.edit().putInt(KEY_BUBBLE_OPACITY, value).apply()

    var bubblePosX: Int
        get() = prefs.getInt(KEY_BUBBLE_POS_X, 20)
        set(value) = prefs.edit().putInt(KEY_BUBBLE_POS_X, value).apply()

    var bubblePosY: Int
        get() = prefs.getInt(KEY_BUBBLE_POS_Y, 200)
        set(value) = prefs.edit().putInt(KEY_BUBBLE_POS_Y, value).apply()

    var backendUrl: String
        get() = (prefs.getString(KEY_BACKEND_URL, "") ?: "").ifBlank { DEFAULT_BACKEND_URL }
        set(value) = prefs.edit().putString(KEY_BACKEND_URL, value.trim()).apply()

    /** Refresh the centrally managed API address from the stable bootstrap endpoint. */
    suspend fun refreshBackendUrl(): Boolean = withContext(Dispatchers.IO) {
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
            val request = Request.Builder().url(BOOTSTRAP_ADMIN_SETTINGS_URL).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext false
                val root = JSONObject(response.body?.string().orEmpty())
                val settings = root.optJSONObject("settings") ?: return@withContext false
                val candidate = settings.optString("backendUrl").trim()
                val uri = android.net.Uri.parse(candidate)
                val valid = uri.scheme == "https" && !uri.host.isNullOrBlank() &&
                    uri.userInfo == null && uri.query == null && uri.fragment == null &&
                    uri.path.orEmpty().trimEnd('/').endsWith("/ask-screen")
                if (!valid) return@withContext false
                prefs.edit().putString(KEY_BACKEND_URL, candidate).apply()
                true
            }
        } catch (_: Exception) { false }
    }

    var apiKeyOverride: String
        get() = prefs.getString(KEY_API_KEY_OVERRIDE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_API_KEY_OVERRIDE, value.trim()).apply()

    var geminiModel: String
        get() = prefs.getString(KEY_GEMINI_MODEL, "gemini-3.8-flash") ?: "gemini-3.8-flash"
        set(value) = prefs.edit().putString(KEY_GEMINI_MODEL, value).apply()

    var windowPreset: WindowSizePreset
        get() {
            val name = prefs.getString(KEY_WINDOW_PRESET, WindowSizePreset.MEDIUM.name)
            return try {
                WindowSizePreset.valueOf(name ?: WindowSizePreset.MEDIUM.name)
            } catch (e: Exception) {
                WindowSizePreset.MEDIUM
            }
        }
        set(value) = prefs.edit().putString(KEY_WINDOW_PRESET, value.name).apply()

    var windowPosX: Int
        get() = prefs.getInt(KEY_WINDOW_POS_X, 40)
        set(value) = prefs.edit().putInt(KEY_WINDOW_POS_X, value).apply()

    var windowPosY: Int
        get() = prefs.getInt(KEY_WINDOW_POS_Y, 120)
        set(value) = prefs.edit().putInt(KEY_WINDOW_POS_Y, value).apply()

    var windowWidth: Int
        get() = prefs.getInt(KEY_WINDOW_WIDTH, 0)
        set(value) = prefs.edit().putInt(KEY_WINDOW_WIDTH, value).apply()

    var windowHeight: Int
        get() = prefs.getInt(KEY_WINDOW_HEIGHT, 0)
        set(value) = prefs.edit().putInt(KEY_WINDOW_HEIGHT, value).apply()

    var textSizeScale: Float
        get() = prefs.getFloat(KEY_TEXT_SIZE_SCALE, 1.0f)
        set(value) = prefs.edit().putFloat(KEY_TEXT_SIZE_SCALE, value).apply()

    var isTtsEnabled: Boolean
        get() = prefs.getBoolean(KEY_TTS_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_TTS_ENABLED, value).apply()

    var ttsSpeed: Float
        get() = prefs.getFloat(KEY_TTS_SPEED, 1.0f)
        set(value) = prefs.edit().putFloat(KEY_TTS_SPEED, value).apply()

    var isPermanentHistoryEnabled: Boolean
        get() = prefs.getBoolean(KEY_PERMANENT_HISTORY, true)
        set(value) = prefs.edit().putBoolean(KEY_PERMANENT_HISTORY, value).apply()

    /** Explicit opt-in; disabled by default. Use only on practice pages where automation is allowed. */
    var isAutoSubmitEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SUBMIT, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SUBMIT, value).apply()

    /** Protects AskScreen windows from supported screenshots, recordings and screen sharing. */
    var isClassroomPrivacyMode: Boolean
        get() = prefs.getBoolean(KEY_CLASSROOM_PRIVACY_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_CLASSROOM_PRIVACY_MODE, value).apply()

    /** Feasible mode asks for practical solutions; false selects Infeasible analysis mode. */
    var isFeasibleMode: Boolean
        get() = prefs.getBoolean(KEY_FEASIBLE_MODE, true)
        set(value) { prefs.edit().putBoolean(KEY_FEASIBLE_MODE, value).apply(); _feasibleModeFlow.value = value }

    /** Class Mode adapts answers to classroom and learning tasks. */
    var isClassMode: Boolean
        get() = prefs.getBoolean(KEY_CLASS_MODE, false)
        set(value) { prefs.edit().putBoolean(KEY_CLASS_MODE, value).apply(); _classModeFlow.value = value }

    var isSpecificTaskEnabled: Boolean
        get() = prefs.getBoolean(KEY_SPECIFIC_TASK_ENABLED, false)
        set(value) { prefs.edit().putBoolean(KEY_SPECIFIC_TASK_ENABLED, value).apply(); _specificTaskEnabledFlow.value = value }

    var specificTaskInstructions: String
        get() = prefs.getString(KEY_SPECIFIC_TASK_TEXT, "") ?: ""
        set(value) { prefs.edit().putString(KEY_SPECIFIC_TASK_TEXT, value).apply(); _specificTaskInstructionsFlow.value = value }

    /** CV text saved separately for Capilo; never replaces the uploaded Specific Task CV. */
    var capiloCvText: String
        get() {
            val accountKey = FirebaseAuth.getInstance().currentUser?.uid ?: "guest"
            return prefs.getString("${KEY_CAPILO_CV_TEXT}_${accountKey}", "") ?: ""
        }
        set(value) {
            val accountKey = FirebaseAuth.getInstance().currentUser?.uid ?: "guest"
            prefs.edit().putString("${KEY_CAPILO_CV_TEXT}_${accountKey}", value.trim()).apply()
        }

    /** Visible Mode shows assistant overlays; Invisible Mode hides overlays but never Android's foreground notification or privacy indicators. */
    var isInterfaceVisible: Boolean
        get() = prefs.getBoolean(KEY_INTERFACE_VISIBLE, true)
        set(value) { prefs.edit().putBoolean(KEY_INTERFACE_VISIBLE, value).apply(); _interfaceVisibleFlow.value = value }

    /** Persistable CV document selected by the user in Settings. */
    var cvDocumentUri: String
        get() = prefs.getString(KEY_CV_DOCUMENT_URI, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CV_DOCUMENT_URI, value).apply()

    /** Speech recognition language: device default, English (Nigeria), or Yoruba (Nigeria). */
    var audioLanguageTag: String
        get() = prefs.getString(KEY_AUDIO_LANGUAGE_TAG, "") ?: ""
        set(value) = prefs.edit().putString(KEY_AUDIO_LANGUAGE_TAG, value).apply()

    var autoMonitorIntervalMs: Long
        get() = prefs.getLong(KEY_AUTO_MONITOR_INTERVAL, 2200L).coerceIn(1500L, 10000L)
        set(value) = prefs.edit().putLong(KEY_AUTO_MONITOR_INTERVAL, value.coerceIn(1500L, 10000L)).apply()

    /** Separate local conversation stores for the general assistant and each floating workspace. */
    fun getWorkspaceHistory(workspaceKey: String): String =
        prefs.getString("workspace_history_${workspaceKey}", "[]") ?: "[]"

    fun saveWorkspaceHistory(workspaceKey: String, serializedMessages: String) {
        prefs.edit().putString("workspace_history_${workspaceKey}", serializedMessages).apply()
    }
}
