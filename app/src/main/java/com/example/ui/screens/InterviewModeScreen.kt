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
fun InterviewModeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val prefs = remember { AskScreenApp.instance.preferencesManager }
    val audio = remember { AudioCaptureManager(context.applicationContext) }
    val listening by audio.isListening.collectAsState()
    var question by remember { mutableStateOf("") }
    var jobDescription by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    DisposableEffect(audio) { onDispose { audio.destroy() } }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) audio.startContinuousListening(languageTag = prefs.audioLanguageTag, onFatalError = { error = it }, onResult = { heard -> question = listOf(question, heard).filter { it.isNotBlank() }.joinToString(" ") })
        else error = "Microphone permission is required."
    }
    fun startListening() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            error = ""
            audio.startContinuousListening(languageTag = prefs.audioLanguageTag, onFatalError = { error = it }, onResult = { heard -> question = listOf(question, heard).filter { it.isNotBlank() }.joinToString(" ") })
        } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    Column(Modifier.fillMaxSize().background(Slate950).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { audio.stopListening(); onBack() }) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text("INTERVIEW MODE", color = ElectricCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("Klevi-inspired interview assistant", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text("Listen to interview questions or type them. Suggested answers use your saved CV when relevant and must not invent qualifications or experience.", color = Slate300, fontSize = 13.sp)
        Card(colors = CardDefaults.cardColors(containerColor = Slate900)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (listening) "Listening through phone microphone…" else "Microphone stopped", color = if (listening) ElectricCyan else Slate400)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { startListening() }, enabled = !listening) { Icon(Icons.Default.Mic, null); Text("Start listening") }
                    OutlinedButton(onClick = { audio.stopContinuousListeningAndFlush() }, enabled = listening) { Icon(Icons.Default.Stop, null); Text("Stop") }
                }
            }
        }
        OutlinedTextField(question, { question = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Interview question") }, minLines = 3)
        OutlinedTextField(jobDescription, { jobDescription = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Job description (optional)") }, minLines = 2)
        Button(onClick = {
            scope.launch {
                busy = true; error = ""; answer = ""
                val prompt = "INTERVIEW MODE. Write a natural, concise, truthful first-person answer. Use the saved CV as source of truth. Never invent employment, qualifications, skills, achievements, dates or employers. If information is missing, say so. Job description: " + jobDescription + "\nInterview question: " + question
                val result = AskScreenApp.instance.repository.askScreenAi(prompt, QueryType.VOICE)
                result.onSuccess { answer = it }.onFailure { error = it.message ?: "Could not generate answer." }
                busy = false
            }
        }, enabled = question.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Preparing answer…" else "Generate interview answer") }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        if (answer.isNotBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = Slate900)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("SUGGESTED ANSWER", color = ElectricCyan, fontWeight = FontWeight.Bold)
                    Text(answer, color = Color.White, lineHeight = 21.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { clipboard.setText(AnnotatedString(answer)); Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show() }) { Icon(Icons.Default.ContentCopy, null); Text("Copy") }
                        TextButton(onClick = {
                            scope.launch {
                                busy = true
                                val result = AskScreenApp.instance.repository.askScreenAi("Make this interview answer sound more natural without adding facts: " + answer, QueryType.TEXT)
                                result.onSuccess { answer = it }.onFailure { error = it.message ?: "Could not revise answer." }
                                busy = false
                            }
                        }, enabled = !busy) { Text("Make natural") }
                    }
                }
            }
        }
        Text("This uses the phone microphone and available on-device speech recognition. It does not claim to capture internal audio from every other app.", color = Slate600, fontSize = 11.sp)
    }
}
