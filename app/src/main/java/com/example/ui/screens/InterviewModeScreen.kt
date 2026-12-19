package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.AskScreenApp
import com.example.data.local.WorkspaceSavedSession
import com.example.data.local.WorkspaceSessionStore
import com.example.data.model.QueryType
import com.example.service.AudioCaptureManager
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun InterviewModeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val prefs = remember { AskScreenApp.instance.preferencesManager }
    val audio = remember { AudioCaptureManager(context.applicationContext) }
    val listening by audio.isListening.collectAsState()
    var question by remember { mutableStateOf("") }
    var jobDescription by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var activeSessionId by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var listeningPaused by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var autoSuggest by remember { mutableStateOf(false) }
    var pendingQuestion by remember { mutableStateOf<String?>(null) }
    var savedSessions by remember { mutableStateOf(WorkspaceSessionStore.load(context, "interview")) }
    var showHistory by remember { mutableStateOf(false) }
    var historySearch by remember { mutableStateOf("") }
    val autoSuggestState by rememberUpdatedState(autoSuggest)
    val scope = rememberCoroutineScope()
    DisposableEffect(audio) { onDispose { audio.destroy() } }

    fun generateAnswer(questionText: String) {
        if (questionText.isBlank()) return
        if (busy) {
            // Keep the newest spoken question instead of silently dropping it while AI is answering.
            pendingQuestion = questionText
            return
        }
        scope.launch {
            busy = true
            error = ""
            answer = ""
            activeSessionId = null
            val prompt = "INTERVIEW MODE. You are helping the USER answer as the interview candidate. Speak in the candidate's first person (I / my), never introduce yourself as an AI or assistant. For identity questions such as name, introduction, background, education, experience or skills, use the user's saved uploaded CV as the primary source of truth and use the exact name and facts written there. Give a direct, natural answer the candidate can say aloud. Never invent or assume personal details, employers, qualifications, dates, skills or achievements. If the CV does not contain the requested fact, do not guess; give a brief honest response or ask the candidate to provide it. Tailor only relevant facts to the job description. Job description: $jobDescription\nInterview question: $questionText"
            val result = AskScreenApp.instance.repository.askScreenAi(prompt, QueryType.VOICE)
            result.onSuccess {
                answer = it
                activeSessionId = WorkspaceSessionStore.save(context, "interview", questionText, questionText, it)
                savedSessions = WorkspaceSessionStore.load(context, "interview")
            }.onFailure { error = it.message ?: "Could not generate answer." }
            busy = false
            val queuedQuestion = pendingQuestion
            pendingQuestion = null
            if (!queuedQuestion.isNullOrBlank() && queuedQuestion != questionText) {
                generateAnswer(queuedQuestion)
            }
        }
    }

    fun handleHeardText(heard: String) {
        if (heard.isBlank()) return
        question = listOf(question, heard).filter { it.isNotBlank() }.joinToString(" ")
        val questionLike = Regex("(?i)\\b(tell me|tell us|walk me through|introduce|yourself|your name|your background|your experience|why|what|how|describe|can you|do you|would you|where|when|which|who|have you|are you|explain)\\b|\\?")
            .containsMatchIn(heard)
        if (autoSuggestState && questionLike) generateAnswer(heard)
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { listeningPaused = false; audio.startContinuousListening(languageTag = prefs.audioLanguageTag, onFatalError = { error = it }, onResult = { heard -> handleHeardText(heard) }) }
        else error = "Microphone permission is required."
    }
    fun startListening() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            error = ""; listeningPaused = false
            audio.startContinuousListening(languageTag = prefs.audioLanguageTag, onFatalError = { error = it }, onResult = { heard -> handleHeardText(heard) })
        } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    Column(Modifier.fillMaxSize().background(Slate950).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { audio.stopContinuousListeningAndFlush(); onBack() }) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text("INTERVIEW MODE", color = ElectricCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("Klevi-inspired interview assistant", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = { savedSessions = WorkspaceSessionStore.load(context, "interview"); showHistory = true }) { Text("History") }
        }
        Text("Listen to interview questions or type them. Suggested answers use your saved CV when relevant and must not invent qualifications or experience.", color = Slate300, fontSize = 13.sp)
        Card(colors = CardDefaults.cardColors(containerColor = Slate900)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (listening) "Listening through phone microphone…" else "Microphone stopped", color = if (listening) ElectricCyan else Slate400)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { startListening() }, enabled = !listening) { Icon(Icons.Default.Mic, null); Text("Start listening") }
                    OutlinedButton(onClick = { audio.pauseContinuousListening(); listeningPaused = true }, enabled = listening && !listeningPaused) { Icon(Icons.Default.Pause, null); Text("Pause") }
                OutlinedButton(onClick = { audio.resumeContinuousListening(); listeningPaused = false }, enabled = listeningPaused) { Icon(Icons.Default.PlayArrow, null); Text("Resume") }
                OutlinedButton(onClick = { audio.stopContinuousListeningAndFlush(); listeningPaused = false }, enabled = listening || listeningPaused) { Icon(Icons.Default.Stop, null); Text("Stop") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Suggest answers automatically", color = Color.White, fontWeight = FontWeight.Medium)
                        Text("When a spoken segment sounds like an interview question.", color = Slate400, fontSize = 11.sp)
                    }
                    Switch(checked = autoSuggest, onCheckedChange = { autoSuggest = it })
                }
            }
        }
        OutlinedTextField(question, { question = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Interview question") }, minLines = 3)
        OutlinedTextField(jobDescription, { jobDescription = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Job description (optional)") }, minLines = 2)
        Button(onClick = { generateAnswer(question) }, enabled = question.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Preparing answer…" else "Generate interview answer") }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        if (answer.isNotBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = Slate900)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("SUGGESTED ANSWER", color = ElectricCyan, fontWeight = FontWeight.Bold)
                    Text(answer, color = Color.White, lineHeight = 21.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { clipboard.setText(AnnotatedString(answer)); Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show() }) { Icon(Icons.Default.ContentCopy, null); Text("Copy") }
                        OutlinedButton(onClick = { question = ""; answer = ""; activeSessionId = null }) { Text("Clear") }
                    }
                    val answerStyles = listOf(
                        "Human" to "Rewrite the existing answer so it sounds natural, confident and conversational, as the candidate speaking. Keep the same facts and meaning. Do not add a greeting or commentary.",
                        "Shorten" to "Shorten the existing answer while preserving its most relevant truthful facts. Keep it easy to say aloud.",
                        "Match my CV" to "Revise the existing answer so every personal fact is supported by the user's saved CV. Remove unsupported claims; do not invent missing details.",
                        "Normal" to "Rewrite the existing answer in clear, straightforward professional language. Keep it first-person and factually unchanged.",
                        "Summary" to "Turn the existing answer into a very concise first-person summary that the candidate can say aloud. Keep only the key relevant facts."
                    )
                    answerStyles.chunked(3).forEach { styleRow ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            styleRow.forEach { (label, instruction) ->
                                TextButton(onClick = {
                                    val previousAnswer = answer
                                    scope.launch {
                                        busy = true
                                        error = ""
                                        val result = AskScreenApp.instance.repository.askScreenAi(
                                            "INTERVIEW MODE. Revise ONLY the candidate's existing answer below. Keep it in first person as the interview candidate, never as an AI. Use the user's saved CV as the source of truth for personal facts; do not invent qualifications, employers, dates, skills or achievements. Keep the job description context relevant. Interview question: $question\\nJob description: $jobDescription\\n$instruction Return only the replacement answer, with no headings or explanation.\\n\\nOriginal answer:\\n$previousAnswer",
                                            QueryType.TEXT
                                        )
                                        result.onSuccess {
                                            answer = it
                                            activeSessionId = WorkspaceSessionStore.save(context, "interview", question, question, it, sessionId = activeSessionId)
                                            savedSessions = WorkspaceSessionStore.load(context, "interview")
                                        }.onFailure { error = it.message ?: "Could not revise answer." }
                                        busy = false
                                    }
                                }, enabled = !busy) { Text(label) }
                            }
                        }
                    }
                }
            }
        }
        Text("Automatic suggestions use simple question-phrase detection and may need review. Speech recognition uses the phone microphone and available on-device language support; it does not claim to capture internal audio from every other app.", color = Slate600, fontSize = 11.sp)
    }
    if (showHistory) {
        AlertDialog(
            onDismissRequest = { showHistory = false },
            title = { Text("Interview history") },
            text = {
                Column(Modifier.heightIn(max = 420.dp)) {
                    OutlinedTextField(historySearch, { historySearch = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Search saved interviews") }, singleLine = true)
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        val filtered = savedSessions.filter { it.title.contains(historySearch, true) || it.primaryText.contains(historySearch, true) || it.secondaryText.contains(historySearch, true) }
                        if (filtered.isEmpty()) Text(if (savedSessions.isEmpty()) "No saved interview sessions yet." else "No matching sessions.")
                        filtered.forEach { session ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = {
                                    question = session.primaryText
                                    answer = session.secondaryText
                                    activeSessionId = session.id
                                    showHistory = false
                                }, modifier = Modifier.weight(1f)) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Text(session.title, maxLines = 2)
                                        Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(session.createdAt)), style = MaterialTheme.typography.labelSmall, color = Slate400)
                                    }
                                }
                                IconButton(onClick = {
                                    WorkspaceSessionStore.delete(context, "interview", session.id)
                                    savedSessions = WorkspaceSessionStore.load(context, "interview")
                                }) { Icon(Icons.Default.Delete, "Delete saved interview", tint = Slate400) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showHistory = false }) { Text("Close") } }
        )
    }
}
