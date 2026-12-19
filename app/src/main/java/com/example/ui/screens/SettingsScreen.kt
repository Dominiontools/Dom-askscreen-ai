package com.example.ui.screens

import android.app.Activity
import android.widget.Toast
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.AskScreenApp
import com.example.service.AskScreenOverlayService
import com.example.data.model.WindowSizePreset
import com.example.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val prefs = remember { AskScreenApp.instance.preferencesManager }
    val scope = rememberCoroutineScope()

    var bubbleSize by remember { mutableIntStateOf(prefs.bubbleSizeDp) }
    var bubbleOpacity by remember { mutableIntStateOf(prefs.bubbleOpacityPercent) }
    var apiKeyOverride by remember { mutableStateOf(prefs.apiKeyOverride) }
    var selectedModel by remember { mutableStateOf(prefs.geminiModel) }
    var selectedPreset by remember { mutableStateOf(prefs.windowPreset) }
    var isTtsEnabled by remember { mutableStateOf(prefs.isTtsEnabled) }
    var ttsSpeed by remember { mutableFloatStateOf(prefs.ttsSpeed) }
    var isPermanentHistory by remember { mutableStateOf(prefs.isPermanentHistoryEnabled) }
    var isAutoSubmit by remember { mutableStateOf(prefs.isAutoSubmitEnabled) }
    var monitorInterval by remember { mutableFloatStateOf(prefs.autoMonitorIntervalMs.toFloat() / 1000f) }
    var audioLanguageTag by remember { mutableStateOf(prefs.audioLanguageTag) }
    var isClassroomPrivacyMode by remember { mutableStateOf(prefs.isClassroomPrivacyMode) }
    val isFeasibleMode by prefs.feasibleModeFlow.collectAsState()
    val isClassMode by prefs.classModeFlow.collectAsState()
    val isSpecificTaskEnabled by prefs.specificTaskEnabledFlow.collectAsState()
    val specificTaskInstructions by prefs.specificTaskInstructionsFlow.collectAsState()
    val isInterfaceVisible by prefs.interfaceVisibleFlow.collectAsState()
    var cvDocumentUri by remember { mutableStateOf(prefs.cvDocumentUri) }

    val cvDocumentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            cvDocumentUri = uri.toString()
            prefs.cvDocumentUri = cvDocumentUri
            Toast.makeText(context, "Specific Task CV saved in Settings.", Toast.LENGTH_SHORT).show()
        }
    }

    var isTestingConnection by remember { mutableStateOf(false) }
    var backendHealthMessage by remember { mutableStateOf("Not checked yet.") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Slate950)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .testTag("settings_screen_content")
    ) {
        Text(
            text = "ASSISTANT SETTINGS",
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = Slate400,
            letterSpacing = 1.sp
        )

        Spacer(modifier = Modifier.height(12.dp))

        SettingsCard(title = "Classroom Privacy Mode", icon = Icons.Default.Security) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Hide AskScreen during supported screen sharing", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text("Turn on before sharing your phone. Turn off to make AskScreen visible again.", fontSize = 11.sp, color = Slate400, lineHeight = 16.sp)
                }
                Switch(
                    checked = isClassroomPrivacyMode,
                    onCheckedChange = { enabled ->
                        isClassroomPrivacyMode = enabled
                        prefs.isClassroomPrivacyMode = enabled
                        (context as? Activity)?.window?.let { activityWindow ->
                            if (enabled) activityWindow.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                            else activityWindow.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                        }
                        AskScreenOverlayService.refreshPrivacyMode()
                        Toast.makeText(context, if (enabled) "Classroom Privacy Mode is on." else "Classroom Privacy Mode is off.", Toast.LENGTH_SHORT).show()
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = ElectricCyan)
                )
            }
            Text("Protected content may appear black or blocked to viewers. Other phone content and notifications are not hidden.", fontSize = 10.sp, color = Slate400, lineHeight = 15.sp)
        }

        Spacer(modifier = Modifier.height(16.dp))

        SettingsCard(title = "Interface Visibility", icon = Icons.Default.Visibility) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(if (isInterfaceVisible) "Visible Mode" else "Invisible Mode", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (isInterfaceVisible) "Show the floating assistant and answer overlays." else "Hide the floating bubble, answer window and quick-action menu.",
                        color = Slate400, fontSize = 11.sp, lineHeight = 16.sp
                    )
                }
                Switch(
                    checked = isInterfaceVisible,
                    onCheckedChange = { visible ->
                        prefs.isInterfaceVisible = visible
                        AskScreenOverlayService.refreshInterfaceVisibility()
                        Toast.makeText(context, if (visible) "Visible Mode enabled." else "Invisible Mode enabled. Use the app or persistent notification to restore.", Toast.LENGTH_LONG).show()
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = ElectricCyan)
                )
            }
            Text(
                "Invisible Mode does not stop the assistant or hide Android's persistent foreground notification, microphone indicator, or screen-capture indicator. Use the notification's Show Assistant action or reopen Settings to restore Visible Mode.",
                color = Slate400, fontSize = 10.sp, lineHeight = 15.sp
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        SettingsCard(title = "Assistant Modes & Specific Task", icon = Icons.Default.Tune) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Feasible Mode", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("Prioritize practical actions that can realistically be completed.", color = Slate400, fontSize = 11.sp)
                }
                Switch(checked = isFeasibleMode, onCheckedChange = { prefs.isFeasibleMode = it }, colors = SwitchDefaults.colors(checkedTrackColor = ElectricCyan))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Infeasible Mode", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("Explain honestly when a task cannot be completed under the stated conditions.", color = Slate400, fontSize = 11.sp)
                }
                Switch(checked = !isFeasibleMode, onCheckedChange = { prefs.isFeasibleMode = !it }, colors = SwitchDefaults.colors(checkedTrackColor = ElectricCyan))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Class Mode", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("Adapt answers to classroom lessons and learning activities.", color = Slate400, fontSize = 11.sp)
                }
                Switch(checked = isClassMode, onCheckedChange = { prefs.isClassMode = it }, colors = SwitchDefaults.colors(checkedTrackColor = ElectricCyan))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Specific Task Mode", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Switch(checked = isSpecificTaskEnabled, onCheckedChange = { prefs.isSpecificTaskEnabled = it }, colors = SwitchDefaults.colors(checkedTrackColor = ElectricCyan))
            }
            OutlinedTextField(
                value = specificTaskInstructions,
                onValueChange = { prefs.specificTaskInstructions = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Saved specific task instructions") },
                placeholder = { Text("Enter the exact task, format or answer rules…") },
                minLines = 3,
                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = ElectricCyan, unfocusedBorderColor = Slate700)
            )
            Text("The main-screen switch and this saved instruction are synchronized.", color = Slate400, fontSize = 10.sp)
        }

        Spacer(modifier = Modifier.height(16.dp))

        SettingsCard(title = "CV & Résumé", icon = Icons.Default.Description) {
            Text(if (cvDocumentUri.isBlank()) "No Specific Task CV uploaded." else "CV document saved in Settings.", color = if (cvDocumentUri.isBlank()) Slate400 else ElectricCyan, fontSize = 12.sp)
            Text("Upload the CV used by Specific Task when that mode is enabled. Capilo has a separate My Text CV box inside its floating panel. Answers must use only facts supported by the relevant CV and must never invent qualifications or work experience.", color = Slate400, fontSize = 11.sp, lineHeight = 16.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = { cvDocumentPicker.launch(arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "text/plain", "application/octet-stream", "*/*")) }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan)) {
                    Text(if (cvDocumentUri.isBlank()) "Upload CV" else "Replace CV", color = Slate950)
                }
                if (cvDocumentUri.isNotBlank()) {
                    OutlinedButton(onClick = { cvDocumentUri = ""; prefs.cvDocumentUri = "" }) { Text("Remove") }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 1. BUBBLE CUSTOMIZATION
        SettingsCard(title = "Floating AI Bubble Customization", icon = Icons.Default.Circle) {
            Text("Bubble Size", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(48 to "Small", 60 to "Medium", 72 to "Large").forEach { (size, label) ->
                    FilterChip(
                        selected = bubbleSize == size,
                        onClick = {
                            bubbleSize = size
                            prefs.bubbleSizeDp = size
                        },
                        label = { Text(label, fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyan,
                            selectedLabelColor = Slate950,
                            containerColor = Slate800,
                            labelColor = Slate300
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Bubble Opacity", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
                Text("$bubbleOpacity%", fontSize = 12.sp, color = ElectricCyan, fontWeight = FontWeight.Bold)
            }

            Slider(
                value = bubbleOpacity.toFloat(),
                onValueChange = {
                    bubbleOpacity = it.toInt()
                    prefs.bubbleOpacityPercent = it.toInt()
                },
                valueRange = 40f..100f,
                colors = SliderDefaults.colors(
                    thumbColor = ElectricCyan,
                    activeTrackColor = ElectricCyan,
                    inactiveTrackColor = Slate800
                )
            )

            // Live Bubble Preview
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Slate800.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                    .padding(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(bubbleSize.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(listOf(ElectricCyan, VibrantPurple)),
                            alpha = bubbleOpacity / 100f
                        )
                        .border(1.5.dp, ElectricCyan, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size((bubbleSize * 0.45).dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text("Live Bubble Preview", fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Bold)
                    Text("Displays above apps with edge snapping", fontSize = 11.sp, color = Slate400)
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 2. WINDOW DEFAULTS
        SettingsCard(title = "Answer Window Preset", icon = Icons.Default.WebAsset) {
            Text("Default Window Size", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                WindowSizePreset.values().forEach { preset ->
                    FilterChip(
                        selected = selectedPreset == preset,
                        onClick = {
                            selectedPreset = preset
                            prefs.windowPreset = preset
                        },
                        label = { Text(preset.label, fontSize = 10.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyan,
                            selectedLabelColor = Slate950,
                            containerColor = Slate800,
                            labelColor = Slate300
                        )
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        SettingsCard(title = "Backend & AI Service Check", icon = Icons.Default.CloudDone) {
            Text("Check whether the AskScreen backend is reachable and which provider integrations are configured. This check does not send an AI question or consume your AI trial.", color = Slate400, fontSize = 11.sp, lineHeight = 16.sp)
            Text(backendHealthMessage, color = Color.White, fontSize = 12.sp)
            Button(
                onClick = {
                    scope.launch {
                        isTestingConnection = true
                        backendHealthMessage = "Checking backend…"
                        val message = withContext(Dispatchers.IO) {
                            runCatching {
                                val askUrl = prefs.backendUrl.trim()
                                val healthUrl = askUrl.replace(Regex("/ask-screen/?$"), "/health")
                                if (healthUrl == askUrl || !healthUrl.startsWith("https://")) {
                                    throw IllegalStateException("The centrally managed backend URL is invalid.")
                                }
                                val request = Request.Builder().url(healthUrl).get().build()
                                OkHttpClient().newCall(request).execute().use { response ->
                                    val body = response.body?.string().orEmpty()
                                    if (!response.isSuccessful) throw IllegalStateException("Backend health check returned HTTP ${response.code}.")
                                    val json = JSONObject(body)
                                    if (json.optString("status") != "ok") throw IllegalStateException("Backend health check did not return OK.")
                                    val providers = json.optJSONObject("providers") ?: JSONObject()
                                    val configured = providers.keys().asSequence()
                                        .filter { providers.optBoolean(it, false) }.toList()
                                    "Backend online. Configured integrations: ${configured.joinToString().ifBlank { "none" }}. This confirms server availability and configuration only—not provider response, available quota or zero-cost usage."
                                }
                            }.getOrElse { "Backend check failed: ${it.message ?: "unknown error"}" }
                        }
                        backendHealthMessage = message
                        isTestingConnection = false
                    }
                },
                enabled = !isTestingConnection,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan)
            ) { Text(if (isTestingConnection) "Checking…" else "Check Backend Status", color = Slate950) }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Backend connection is centrally managed by the administrator.

        // 4. VOICE & TTS
        SettingsCard(title = "Voice & Text-To-Speech", icon = Icons.Default.VolumeUp) {
            Text("Speech recognition language", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
            Text("Choose the language spoken into your microphone. Support depends on your Android speech-recognition provider.", fontSize = 11.sp, color = Slate400)
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                listOf("" to "Device default", "en-NG" to "English", "yo-NG" to "Yoruba").forEach { (tag, label) ->
                    FilterChip(
                        selected = audioLanguageTag == tag,
                        onClick = {
                            audioLanguageTag = tag
                            prefs.audioLanguageTag = tag
                        },
                        label = { Text(label, fontSize = 10.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCyan,
                            selectedLabelColor = Slate950,
                            containerColor = Slate800,
                            labelColor = Slate300
                        )
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Auto-Speak Answers", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
                    Text("Read answers aloud automatically via TTS", fontSize = 11.sp, color = Slate400)
                }
                Switch(
                    checked = isTtsEnabled,
                    onCheckedChange = {
                        isTtsEnabled = it
                        prefs.isTtsEnabled = it
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = ElectricCyan)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Speech Rate", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
                Text(String.format("%.2fx", ttsSpeed), fontSize = 12.sp, color = ElectricCyan, fontWeight = FontWeight.Bold)
            }

            Slider(
                value = ttsSpeed,
                onValueChange = {
                    ttsSpeed = it
                    prefs.ttsSpeed = it
                },
                valueRange = 0.75f..1.5f,
                colors = SliderDefaults.colors(
                    thumbColor = ElectricCyan,
                    activeTrackColor = ElectricCyan,
                    inactiveTrackColor = Slate800
                )
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // PRACTICE AUTOMATION
        SettingsCard(title = "Practice Automation", icon = Icons.Default.Settings) {
            Text(
                "Auto-monitoring is started or paused from the persistent AskScreen notification. It checks for stable screen changes and analyses a changed screen. Android may stop background work to save battery.",
                fontSize = 11.sp, color = Slate300, lineHeight = 16.sp
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Select and submit practice answers", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
                    Text("Off by default. Requires the optional accessibility service and only works on pages exposing accessible answer and Submit controls.", fontSize = 11.sp, color = Slate400)
                }
                Switch(
                    checked = isAutoSubmit,
                    onCheckedChange = {
                        isAutoSubmit = it
                        prefs.isAutoSubmitEnabled = it
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = ElectricCyan)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    try { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    catch (e: Exception) { Toast.makeText(context, "Open Android Settings > Accessibility to enable AskScreen AI", Toast.LENGTH_LONG).show() }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Open Android Accessibility Settings") }
            Spacer(modifier = Modifier.height(12.dp))
            Text("Screen check interval: ${String.format("%.1f", monitorInterval)} seconds", fontSize = 12.sp, color = Color.White)
            Slider(
                value = monitorInterval,
                onValueChange = {
                    monitorInterval = it
                    prefs.autoMonitorIntervalMs = (it * 1000).toLong()
                },
                valueRange = 1.5f..10f,
                colors = SliderDefaults.colors(thumbColor = ElectricCyan, activeTrackColor = ElectricCyan, inactiveTrackColor = Slate800)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 5. PRIVACY & SAFETY
        SettingsCard(title = "Privacy & Safety", icon = Icons.Default.Security) {
            Text(
                if (isClassroomPrivacyMode) "Classroom Privacy Mode is ON." else "Classroom Privacy Mode is OFF.",
                fontSize = 12.sp,
                color = if (isClassroomPrivacyMode) ElectricCyan else Slate400,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                "Screen-sharing apps and Android devices differ. Protected areas may appear black or blocked to viewers; notifications and other device content are not hidden by this setting.",
                fontSize = 10.sp, color = Slate400, lineHeight = 15.sp
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "• Screen and microphone capture are user-started and remain active only while the session is running.\n" +
                        "• Android may block capture of secure, DRM-protected, or otherwise restricted screens.\n" +
                        "• Automatic answer interaction is off by default and requires Android Accessibility permission.\n" +
                        "• Accessibility automation is best-effort; custom controls and some apps/browsers may not expose clickable answers.\n" +
                        "• Review the AI request and app privacy settings before using screen or audio capture. Local history can be disabled below.",
                fontSize = 11.sp,
                color = Slate300,
                lineHeight = 17.sp
            )

            Spacer(modifier = Modifier.height(12.dp))
            Text(
                "Screen images, recognized speech and files you submit may be processed by the configured AI provider. Review the full policy before using sensitive content.",
                fontSize = 11.sp,
                color = Slate400,
                lineHeight = 16.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Dominiontools/Dom-askscreen-ai/blob/feature/admin-monitoring-dashboard/docs/PRIVACY_POLICY.md")))
                        }.onFailure {
                            Toast.makeText(context, "Could not open the Privacy Policy.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Privacy Policy", fontSize = 11.sp) }
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Dominiontools/Dom-askscreen-ai/blob/feature/admin-monitoring-dashboard/docs/TERMS_OF_SERVICE.md")))
                        }.onFailure {
                            Toast.makeText(context, "Could not open the Terms of Service.", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Terms of Service", fontSize = 11.sp) }
            }
            Text(
                "Privacy requests and account deletion requests: Dominiontools56@gmail.com. Self-service account deletion is not yet available in this development build.",
                fontSize = 10.sp,
                color = Slate400,
                lineHeight = 15.sp
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Save Chat History Locally", fontSize = 13.sp, color = Color.White)
                Switch(
                    checked = isPermanentHistory,
                    onCheckedChange = {
                        isPermanentHistory = it
                        prefs.isPermanentHistoryEnabled = it
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = ElectricCyan)
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
fun SettingsCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Slate900,
        border = BorderStroke(1.dp, Slate800)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = icon, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
            Spacer(modifier = Modifier.height(14.dp))
            content()
        }
    }
}
