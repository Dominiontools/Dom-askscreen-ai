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
import com.example.data.model.QueryType
import com.example.service.AudioCaptureManager
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun MeetingModeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val prefs = remember { AskScreenApp.instance.preferencesManager }
    val audio = remember { AudioCaptureManager(context.applicationContext) }
    val listening by audio.isListening.collectAsState()
    var transcript by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var outputKind by remember { mutableStateOf("Meeting notes") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    DisposableEffect(audio) { onDispose { audio.destroy() } }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) audio.startContinuousListening(languageTag = prefs.audioLanguageTag, onFatalError = { error = it }, onResult = { heard -> transcript = listOf(transcript, heard).filter { it.isNotBlank() }.joinToString(" ") })
        else error = "Microphone permission is required."
    }
    fun startListening() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            error = ""
            audio.startContinuousListening(languageTag = prefs.audioLanguageTag, onFatalError = { error = it }, onResult = { heard -> transcript = listOf(transcript, heard).filter { it.isNotBlank() }.joinToString(" ") })
        } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun generate(kind: String) {
        scope.launch {
            busy = true; error = ""; output = ""; outputKind = kind
            val instruction = when (kind) {
                "Decisions & actions" -> "Extract only explicit decisions, action items, owners and deadlines. Mark missing owners or dates as Not stated."
                "Follow-up email" -> "Draft a professional follow-up email based only on this transcript. Do not invent attendees, promises, dates or decisions."
                else -> "Create structured meeting minutes with summary, discussion points, decisions, action items, owners and deadlines. Mark anything not stated as Not stated."
            }
            val result = AskScreenApp.instance.repository.askScreenAi("MEETING MODE. " + instruction + "\nDo not invent details. Transcript:\n" + transcript, QueryType.TRANSCRIPTION)
            result.onSuccess { output = it }.onFailure { error = it.message ?: "Could not process meeting." }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().background(Slate950).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { audio.stopListening(); onBack() }) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text("MEETING MODE", color = ElectricCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("NoteMotion-inspired meeting assistant", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text("Transcribe a meeting, then create minutes, decisions, action items or a follow-up email.", color = Slate300, fontSize = 13.sp)
        Card(colors = CardDefaults.cardColors(containerColor = Slate900)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (listening) "Listening through phone microphone…" else "Microphone stopped", color = if (listening) ElectricCyan else Slate400)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { startListening() }, enabled = !listening) { Icon(Icons.Default.Mic, null); Text("Start meeting") }
                    OutlinedButton(onClick = { audio.stopContinuousListeningAndFlush() }, enabled = listening) { Icon(Icons.Default.Stop, null); Text("Stop") }
                }
            }
        }
        OutlinedTextField(transcript, { transcript = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Meeting transcript / notes") }, placeholder = { Text("Transcript appears here. You can also paste or edit notes…") }, minLines = 6)
        Button(onClick = { generate("Meeting notes") }, enabled = transcript.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Processing…" else "Create meeting summary") }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { generate("Decisions & actions") }, enabled = transcript.isNotBlank() && !busy, modifier = Modifier.weight(1f)) { Text("Decisions & actions") }
            OutlinedButton(onClick = { generate("Follow-up email") }, enabled = transcript.isNotBlank() && !busy, modifier = Modifier.weight(1f)) { Text("Follow-up email") }
        }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        if (output.isNotBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = Slate900)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(outputKind.uppercase(), color = ElectricCyan, fontWeight = FontWeight.Bold)
                    Text(output, color = Color.White, lineHeight = 21.sp)
                    OutlinedButton(onClick = { clipboard.setText(AnnotatedString(output)); Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show() }) { Icon(Icons.Default.ContentCopy, null); Text("Copy") }
                }
            }
        }
        Text("The microphone is used for transcription. Internal playback capture depends on Android and the source app and is not guaranteed.", color = Slate500, fontSize = 11.sp)
    }
}
