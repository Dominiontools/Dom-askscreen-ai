package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.AskScreenApp
import com.example.data.model.QueryType
import com.example.service.AudioCaptureManager
import com.example.ui.theme.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@Composable
fun InterviewModeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val audio = remember { AudioCaptureManager(context) }
    val scope = rememberCoroutineScope()
    val listening by audio.isListening.collectAsState()
    val liveCaption by audio.liveCaptions.collectAsState()
    var transcript by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var hasMic by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasMic = granted
        if (granted) startInterviewListening(audio, { transcript = appendDistinct(transcript, it) }, { error = it })
        else error = "Microphone permission is needed for interview listening."
    }
    DisposableEffect(audio) { onDispose { audio.destroy() } }
    BackHandler { if (listening) audio.stopListening(); onBack() }

    Column(Modifier.fillMaxSize().background(Slate950).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (listening) audio.stopListening(); onBack() }) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text("INTERVIEW MODE", color = ElectricCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text("Live interview assistant", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Surface(color = if (listening) Color(0xFF14532D) else Slate800, shape = RoundedCornerShape(50)) {
                Text(if (listening) "LISTENING" else "READY", color = Color.White, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
        ModeInfoCard("Klevi-inspired interview support", "Listen to the interviewer, turn the transcript into a suggested response, and use your saved CV as the source of truth. You stay in control of what you say.")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = {
                error = ""
                if (hasMic) startInterviewListening(audio, { transcript = appendDistinct(transcript, it) }, { error = it })
                else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }, modifier = Modifier.weight(1f), enabled = !listening) {
                Icon(Icons.Default.Mic, null); Spacer(Modifier.width(6.dp)); Text("Start listening")
            }
            OutlinedButton(onClick = { audio.stopListening() }, enabled = listening, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Stop, null); Spacer(Modifier.width(6.dp)); Text("Stop")
            }
        }
        Text("LIVE TRANSCRIPT", color = ElectricCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(value = transcript, onValueChange = { transcript = it }, modifier = Modifier.fillMaxWidth(), minLines = 5, label = { Text("Interviewer questions and your notes") }, placeholder = { Text("The recognized speech will appear here. You can also edit it.") })
        if (liveCaption.isNotBlank() && listening) Text("Recognizing: $liveCaption", color = Slate400, fontSize = 11.sp)
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        Button(onClick = {
            if (transcript.isBlank()) { error = "Capture or enter the interviewer's question first."; return@Button }
            busy = true; error = ""
            scope.launch {
                val prompt = """Act as a truthful, real-time interview coach. Based on the interviewer's transcript below, identify the latest question and draft a concise, natural first-person answer the candidate can say aloud. Use the user's attached CV if available and treat it as the source of truth. Do not invent employers, qualifications, dates, skills, achievements or experience. If the CV does not support an answer, say what information is missing and offer an honest way to respond. Keep the answer relevant to the question.

INTERVIEW TRANSCRIPT:
$transcript"""
                val result = AskScreenApp.instance.repository.askScreenAi(prompt, QueryType.AUDIO)
                result.onSuccess { answer = it }.onFailure { error = it.message ?: "Could not generate an interview suggestion." }
                busy = false
            }
        }, enabled = !busy && transcript.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "Preparing suggestion…" else "Suggest an answer")
        }
        if (answer.isNotBlank()) {
            ModeInfoCard("SUGGESTED RESPONSE", answer)
            OutlinedButton(onClick = { copyText(context, answer) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.width(8.dp)); Text("Copy answer")
            }
        }
        Text("Tip: Start with a clear, honest answer. Edit the suggestion so it reflects your own words and experience.", color = Slate400, fontSize = 11.sp)
    }
}

@Composable
fun MeetingModeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val audio = remember { AudioCaptureManager(context) }
    val scope = rememberCoroutineScope()
    val listening by audio.isListening.collectAsState()
    val liveCaption by audio.liveCaptions.collectAsState()
    var transcript by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf("summary") }
    var search by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(loadMeetingHistory(context)) }
    var hasMic by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasMic = granted
        if (granted) startMeetingListening(audio, { transcript = appendDistinct(transcript, it) }, { error = it })
        else error = "Microphone permission is needed for meeting transcription."
    }
    DisposableEffect(audio) { onDispose { audio.destroy() } }
    BackHandler { if (listening) audio.stopListening(); onBack() }

    Column(Modifier.fillMaxSize().background(Slate950).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (listening) audio.stopListening(); onBack() }) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text("MEETING MODE", color = ElectricCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Text("Meeting notes & copilot", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Surface(color = if (listening) Color(0xFF14532D) else Slate800, shape = RoundedCornerShape(50)) {
                Text(if (listening) "LISTENING" else "READY", color = Color.White, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
        }
        ModeInfoCard("NoteMotion-inspired meeting assistant", "Transcribe a meeting, extract its key points and decisions, identify action items, and prepare follow-up messages.")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = {
                error = ""
                if (hasMic) startMeetingListening(audio, { transcript = appendDistinct(transcript, it) }, { error = it })
                else micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }, modifier = Modifier.weight(1f), enabled = !listening) {
                Icon(Icons.Default.Mic, null); Spacer(Modifier.width(6.dp)); Text("Start meeting")
            }
            OutlinedButton(onClick = { audio.stopListening() }, enabled = listening, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Stop, null); Spacer(Modifier.width(6.dp)); Text("Stop")
            }
        }
        Text("MEETING TRANSCRIPT", color = ElectricCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(value = transcript, onValueChange = { transcript = it }, modifier = Modifier.fillMaxWidth(), minLines = 6, label = { Text("Transcript") }, placeholder = { Text("Meeting speech will appear here. You can edit or paste notes.") })
        if (liveCaption.isNotBlank() && listening) Text("Recognizing: $liveCaption", color = Slate400, fontSize = 11.sp)
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        Text("WHAT SHOULD I PREPARE?", color = ElectricCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("summary" to "Summary", "actions" to "Decisions & actions", "email" to "Follow-up email").forEach { (key, label) ->
                FilterChip(selected = action == key, onClick = { action = key }, label = { Text(label, fontSize = 10.sp) })
            }
        }
        Button(onClick = {
            if (transcript.isBlank()) { error = "Record or paste meeting notes first."; return@Button }
            busy = true; error = ""
            scope.launch {
                val task = when (action) {
                    "actions" -> "Extract only supported decisions, owners, deadlines and action items. Mark unknown owners or dates as not specified."
                    "email" -> "Draft a concise professional follow-up email based only on the meeting. Include agreed decisions and action items; do not invent recipients, commitments or dates."
                    else -> "Create a concise structured meeting summary with topics, key points, decisions and unresolved questions."
                }
                val prompt = """You are a careful meeting assistant. $task Preserve names and meaning. Do not invent facts.

MEETING TRANSCRIPT:
$transcript"""
                val result = AskScreenApp.instance.repository.askScreenAi(prompt, QueryType.TEXT)
                result.onSuccess { output = it }.onFailure { error = it.message ?: "Could not process the meeting." }
                busy = false
            }
        }, enabled = !busy && transcript.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "Working…" else "Generate meeting notes")
        }
        if (output.isNotBlank()) {
            ModeInfoCard("RESULT", output)
            OutlinedButton(onClick = { copyText(context, output) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.ContentCopy, null); Spacer(Modifier.width(8.dp)); Text("Copy result")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                if (transcript.isNotBlank()) {
                    history = saveMeetingHistory(context, transcript)
                    error = "Meeting transcript saved on this device."
                }
            }, modifier = Modifier.weight(1f), enabled = transcript.isNotBlank()) { Text("Save transcript") }
            OutlinedButton(onClick = { transcript = ""; output = ""; error = "" }, modifier = Modifier.weight(1f)) { Text("New meeting") }
        }
        HorizontalDivider(color = Slate700)
        Text("SAVED MEETINGS", color = ElectricCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(value = search, onValueChange = { search = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search saved transcripts") })
        val filtered = history.filter { it.second.contains(search, ignoreCase = true) }
        if (filtered.isEmpty()) Text("No saved meetings match your search.", color = Slate400, fontSize = 12.sp)
        filtered.forEach { (date, savedTranscript) ->
            Card(colors = CardDefaults.cardColors(containerColor = Slate900), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(date, color = ElectricCyan, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    Text(savedTranscript.take(240), color = Color.White, fontSize = 12.sp)
                    TextButton(onClick = { transcript = savedTranscript; output = "" }) { Text("Open transcript") }
                }
            }
        }
        Text("Audio source: microphone input. Capturing playback audio directly from other apps requires a separate Android playback-capture permission path and is not claimed by this version.", color = Slate400, fontSize = 10.sp)
    }
}

@Composable
private fun ModeInfoCard(title: String, body: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Slate900), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = ElectricCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text(body, color = Color.White, fontSize = 13.sp, lineHeight = 19.sp)
        }
    }
}

private fun startInterviewListening(audio: AudioCaptureManager, onResult: (String) -> Unit, onError: (String) -> Unit) {
    audio.startContinuousListening(onFatalError = onError, onResult = onResult)
}

private fun startMeetingListening(audio: AudioCaptureManager, onResult: (String) -> Unit, onError: (String) -> Unit) {
    audio.startContinuousListening(onFatalError = onError, onResult = onResult)
}

private fun appendDistinct(existing: String, incoming: String): String {
    val clean = incoming.trim()
    if (clean.isBlank()) return existing
    if (existing.endsWith(clean) || existing.split("\n").lastOrNull() == clean) return existing
    return if (existing.isBlank()) clean else "$existing\n$clean"
}

private fun copyText(context: Context, value: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("DOM ASK AI", value))
}

private fun loadMeetingHistory(context: Context): List<Pair<String, String>> {
    val raw = context.getSharedPreferences("domask_meeting_history", Context.MODE_PRIVATE).getString("items", "[]") ?: "[]"
    return runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            item.optString("date") to item.optString("transcript")
        }.reversed()
    }.getOrDefault(emptyList())
}

private fun saveMeetingHistory(context: Context, transcript: String): List<Pair<String, String>> {
    val prefs = context.getSharedPreferences("domask_meeting_history", Context.MODE_PRIVATE)
    val existing = loadMeetingHistory(context).toMutableList()
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date())
    existing.add(0, date to transcript)
    val array = JSONArray()
    existing.take(50).forEach { (savedDate, savedTranscript) ->
        array.put(JSONObject().put("date", savedDate).put("transcript", savedTranscript))
    }
    prefs.edit().putString("items", array.toString()).apply()
    return existing.take(50)
}
