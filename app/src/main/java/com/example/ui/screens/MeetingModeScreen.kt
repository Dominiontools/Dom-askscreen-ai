package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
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
import com.example.data.local.WorkspaceSessionStore
import com.example.data.model.MediaItem
import com.example.data.model.QueryType
import com.example.service.AudioCaptureManager
import com.example.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MeetingModeScreen(onBack: () -> Unit, workspaceKey: String = "meeting", displayTitle: String = "MEETING MODE") {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val prefs = remember { AskScreenApp.instance.preferencesManager }
    val audio = remember { AudioCaptureManager(context.applicationContext) }
    val listening by audio.isListening.collectAsState()
    var transcript by remember { mutableStateOf("") }
    var meetingQuestion by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var activeSessionId by remember { mutableStateOf<String?>(null) }
    var outputKind by remember { mutableStateOf("Meeting notes") }
    var busy by remember { mutableStateOf(false) }
    var transcriptionPaused by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var attachedFiles by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var attachmentNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var attachmentPaths by remember { mutableStateOf<List<String>>(emptyList()) }
    var archivedAttachmentNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var savedSessions by remember { mutableStateOf(WorkspaceSessionStore.load(context, workspaceKey)) }
    var showHistory by remember { mutableStateOf(false) }
    var historySearch by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    DisposableEffect(audio) { onDispose { audio.destroy() } }
    LaunchedEffect(transcript, output, workspaceKey) {
        if (transcript.isNotBlank()) {
            kotlinx.coroutines.delay(700)
            activeSessionId = WorkspaceSessionStore.save(
                context, workspaceKey, if (workspaceKey == "capilo") "Capilo transcript" else "Meeting transcript",
                transcript, output,
                attachmentNames.joinToString("\n"),
                sessionId = activeSessionId,
                attachmentPaths = attachmentPaths.joinToString("\n")
            )
            savedSessions = WorkspaceSessionStore.load(context, workspaceKey)
        }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { transcriptionPaused = false; audio.startContinuousListening(languageTag = prefs.audioLanguageTag, onFatalError = { error = it }, onResult = { heard -> transcript = listOf(transcript, heard).filter { it.isNotBlank() }.joinToString(" ") }) }
        else error = "Microphone permission is required."
    }
    val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                try {
                    val item = withContext(Dispatchers.IO) {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw IllegalStateException("The selected file could not be opened.")
                        if (bytes.isEmpty()) throw IllegalStateException("The selected file is empty.")
                        if (bytes.size > 10 * 1024 * 1024) throw IllegalStateException("Each meeting attachment must be 10 MB or smaller.")
                        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getString(0) else null
                        } ?: uri.lastPathSegment ?: "meeting-attachment"
                        // Some Android document providers report DOCX as application/octet-stream.
                        // Use the filename extension as a fallback so valid Word files still work.
                        val extension = name.substringAfterLast('.', "").lowercase()
                        val detectedMime = context.contentResolver.getType(uri)?.lowercase().orEmpty()
                        val docxMime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        val sourceMime = when {
                            detectedMime == docxMime || extension == "docx" -> docxMime
                            detectedMime.isNotBlank() && detectedMime != "application/octet-stream" -> detectedMime
                            extension == "pdf" -> "application/pdf"
                            extension == "txt" -> "text/plain"
                            extension == "png" -> "image/png"
                            extension in setOf("jpg", "jpeg") -> "image/jpeg"
                            extension == "webp" -> "image/webp"
                            extension == "heic" -> "image/heic"
                            extension == "heif" -> "image/heif"
                            extension == "gif" -> "image/gif"
                            else -> detectedMime.ifBlank { "application/octet-stream" }
                        }
                        // DOCX is converted to plain text on-device because the backend accepts text, PDF and images, not raw DOCX.
                        val mime = if (sourceMime == docxMime) "text/plain" else sourceMime
                        val supportedMimes = setOf("application/pdf", "text/plain", "image/png", "image/jpeg", "image/webp", "image/heic", "image/heif", "image/gif")
                        if (mime !in supportedMimes) {
                            throw IllegalStateException("Unsupported file type. Please use PDF, TXT, DOCX, PNG, JPG, WEBP, HEIC, HEIF or GIF.")
                        }
                        val preparedBytes = if (sourceMime == docxMime) extractMeetingDocxText(bytes).toByteArray(Charsets.UTF_8) else bytes
                        if (preparedBytes.isEmpty()) throw IllegalStateException("The selected document contains no readable text.")
                        val attachmentDir = java.io.File(context.filesDir, "meeting_attachments")
                        if (!attachmentDir.exists() && !attachmentDir.mkdirs()) {
                            throw IllegalStateException("Could not save this attachment on the device.")
                        }
                        val storedExtension = when {
                            mime == "application/pdf" -> ".pdf"
                            mime == "text/plain" -> ".txt"
                            mime.startsWith("image/") -> "." + mime.substringAfter("/").replace("jpeg", "jpg")
                            else -> ".dat"
                        }
                        val storedFile = java.io.File(attachmentDir, java.util.UUID.randomUUID().toString() + storedExtension)
                        storedFile.writeBytes(preparedBytes)
                        Triple(MediaItem(mimeType = mime, base64Data = Base64.encodeToString(preparedBytes, Base64.NO_WRAP), fileName = name), name, storedFile.absolutePath)
                    }
                    val existingBytes = attachedFiles.sumOf { it.base64Data.length.toLong() * 3L / 4L }
                    val newBytes = item.first.base64Data.length.toLong() * 3L / 4L
                    when {
                        attachedFiles.size >= 5 -> {
                            runCatching { java.io.File(item.third).delete() }
                            error = "You can attach up to 5 files to one meeting."
                        }
                        existingBytes + newBytes > 2_700_000L -> {
                            runCatching { java.io.File(item.third).delete() }
                            error = "Meeting attachments must stay under 2.7 MB combined so the request fits the server limit."
                        }
                        else -> {
                            attachedFiles = attachedFiles + item.first
                            attachmentNames = attachmentNames + item.second
                            attachmentPaths = attachmentPaths + item.third
                            error = ""
                        }
                    }
                } catch (e: Exception) {
                    error = e.message ?: "Could not add this attachment."
                }
            }
        }
    }

    fun startListening() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            error = ""; transcriptionPaused = false
            audio.startContinuousListening(languageTag = prefs.audioLanguageTag, onFatalError = { error = it }, onResult = { heard -> transcript = listOf(transcript, heard).filter { it.isNotBlank() }.joinToString(" ") })
        } else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun generate(kind: String) {
        scope.launch {
            busy = true; error = ""; output = ""; outputKind = kind
            val instruction = when (kind) {
                "Decisions & actions" -> "Extract only explicit decisions, action items, owners and deadlines. Mark missing owners or dates as Not stated."
                "Follow-up email" -> "Draft a professional follow-up email based only on this transcript and attached meeting materials. Do not invent attendees, promises, dates or decisions."
                "Suggested reply" -> "Suggest one concise, natural response I could say next in this meeting. Use only the transcript and attached context. Do not invent facts, promises, decisions, owners or dates."
                "Ask about meeting" -> "Answer the user's question using only the captured meeting transcript and attached context. If the answer is not present, say that it is not stated."
                else -> "Create structured meeting minutes with summary, discussion points, decisions, action items, owners and deadlines. Mark anything not stated as Not stated."
            }
            val prompt = "MEETING MODE. $instruction\nDo not invent details. Treat attached files as meeting context, not as proof of anything absent from the materials. Transcript and notes:\n$transcript" + if (kind == "Ask about meeting") "\nUser question: $meetingQuestion" else ""
            val result = AskScreenApp.instance.repository.askScreenAi(prompt, QueryType.TRANSCRIPTION, files = attachedFiles)
            result.onSuccess {
                output = it
                activeSessionId = WorkspaceSessionStore.save(
                    context, workspaceKey, outputKind, transcript, it,
                    attachmentNames.joinToString("\n"),
                    attachmentPaths = attachmentPaths.joinToString("\n")
                )
                savedSessions = WorkspaceSessionStore.load(context, workspaceKey)
            }.onFailure { error = it.message ?: "Could not process meeting." }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().background(Slate950).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { audio.stopContinuousListeningAndFlush(); onBack() }) { Icon(Icons.Default.ArrowBack, "Back", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(displayTitle, color = ElectricCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(if (workspaceKey == "capilo") "Capilo — live meeting copilot" else "NoteMotion-inspired meeting assistant", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            TextButton(onClick = { savedSessions = WorkspaceSessionStore.load(context, workspaceKey); showHistory = true }) { Text("History") }
        }
        Text("Transcribe a meeting, attach supporting documents or screenshots, then create minutes, decisions, action items or a follow-up email.", color = Slate300, fontSize = 13.sp)
        Card(colors = CardDefaults.cardColors(containerColor = Slate900)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (listening) "Listening through phone microphone…" else "Microphone stopped", color = if (listening) ElectricCyan else Slate400)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { startListening() }, enabled = !listening) { Icon(Icons.Default.Mic, null); Text("Start meeting") }
                    OutlinedButton(onClick = { audio.pauseContinuousListening(); transcriptionPaused = true }, enabled = listening && !transcriptionPaused) { Icon(Icons.Default.Pause, null); Text("Pause") }
                OutlinedButton(onClick = { audio.resumeContinuousListening(); transcriptionPaused = false }, enabled = transcriptionPaused) { Icon(Icons.Default.PlayArrow, null); Text("Resume") }
                OutlinedButton(onClick = { audio.stopContinuousListeningAndFlush(); transcriptionPaused = false }, enabled = listening || transcriptionPaused) { Icon(Icons.Default.Stop, null); Text("Stop") }
                }
            }
        }
        OutlinedTextField(transcript, { transcript = it }, modifier = Modifier.fillMaxWidth(), label = { Text(if (workspaceKey == "capilo") "Live transcript / notes (auto-saved)" else "Meeting transcript / notes") }, placeholder = { Text("Transcript appears here. You can also paste or edit notes…") }, minLines = 6)
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = { clipboard.setText(AnnotatedString(transcript)); Toast.makeText(context, "Transcript copied", Toast.LENGTH_SHORT).show() }, enabled = transcript.isNotBlank()) {
                Icon(Icons.Default.ContentCopy, null); Text("Copy transcript")
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { attachmentPicker.launch(arrayOf("image/*", "application/pdf", "text/plain", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")) }, enabled = !busy) {
                Icon(Icons.Default.AttachFile, null); Text("Add document / screenshot")
            }
            Text(attachedFiles.size.toString() + "/5 attached · 2.7 MB combined max", color = Slate400, fontSize = 11.sp)
        }
        if (archivedAttachmentNames.isNotEmpty()) {
            Text("Previously saved attachment names (their files are not available on this device):", color = Slate400, fontSize = 11.sp)
            archivedAttachmentNames.forEach { name -> Text("• $name", color = Slate300, fontSize = 12.sp) }
        }
        attachmentNames.forEachIndexed { index, name ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(name, color = Slate300, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1)
                IconButton(onClick = {
                    attachmentPaths.getOrNull(index)?.let { storedPath -> runCatching { java.io.File(storedPath).delete() } }
                    attachedFiles = attachedFiles.filterIndexed { i, _ -> i != index }
                    attachmentNames = attachmentNames.filterIndexed { i, _ -> i != index }
                    attachmentPaths = attachmentPaths.filterIndexed { i, _ -> i != index }
                }) { Icon(Icons.Default.Close, "Remove attachment", tint = Slate400) }
            }
        }
        if (workspaceKey == "capilo") {
                OutlinedButton(onClick = { generate("Suggested reply") }, enabled = transcript.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) { Text("Suggest a reply from the live transcript") }
                OutlinedTextField(value = meetingQuestion, onValueChange = { meetingQuestion = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Ask Capilo about this meeting") }, placeholder = { Text("What did we agree? Who owns the next step?") }, minLines = 2)
                OutlinedButton(onClick = { generate("Ask about meeting") }, enabled = transcript.isNotBlank() && meetingQuestion.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) { Text("Ask about meeting") }
            }
            Button(onClick = { generate("Meeting notes") }, enabled = (transcript.isNotBlank() || attachedFiles.isNotEmpty()) && !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Processing…" else "Create meeting summary") }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { generate("Decisions & actions") }, enabled = (transcript.isNotBlank() || attachedFiles.isNotEmpty()) && !busy, modifier = Modifier.weight(1f)) { Text("Decisions & actions") }
            OutlinedButton(onClick = { generate("Follow-up email") }, enabled = (transcript.isNotBlank() || attachedFiles.isNotEmpty()) && !busy, modifier = Modifier.weight(1f)) { Text("Follow-up email") }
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
        Text("Saved meeting outputs are stored locally on this device. Microphone capture uses on-device speech recognition; internal playback capture depends on Android and the source app and is not guaranteed.", color = Slate600, fontSize = 11.sp)
    }
    if (showHistory) {
        AlertDialog(
            onDismissRequest = { showHistory = false },
            title = { Text("Meeting history") },
            text = {
                Column(Modifier.heightIn(max = 420.dp)) {
                    OutlinedTextField(historySearch, { historySearch = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Search saved meetings") }, singleLine = true)
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        val filtered = savedSessions.filter { it.title.contains(historySearch, true) || it.primaryText.contains(historySearch, true) || it.secondaryText.contains(historySearch, true) }
                        if (filtered.isEmpty()) Text(if (savedSessions.isEmpty()) "No saved meeting sessions yet." else "No matching sessions.")
                        filtered.forEach { session ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = {
                                    transcript = session.primaryText
                                    output = session.secondaryText
                                    outputKind = session.title
                                    activeSessionId = session.id
                                    archivedAttachmentNames = emptyList()
                                    attachmentNames = session.attachmentNames.lines().filter { it.isNotBlank() }
                                    attachmentPaths = session.attachmentPaths.lines().filter { it.isNotBlank() }
                                    attachedFiles = emptyList()
                                    showHistory = false
                                    scope.launch {
                                        val restored = withContext(Dispatchers.IO) {
                                            attachmentPaths.mapNotNull { storedPath ->
                                                runCatching {
                                                    val file = java.io.File(storedPath)
                                                    if (!file.isFile) return@runCatching null
                                                    val bytes = file.readBytes()
                                                    val mime = when (file.extension.lowercase()) {
                                                        "pdf" -> "application/pdf"
                                                        "txt" -> "text/plain"
                                                        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                                                        "png" -> "image/png"
                                                        "jpg", "jpeg" -> "image/jpeg"
                                                        "webp" -> "image/webp"
                                                        "heic" -> "image/heic"
                                                        "heif" -> "image/heif"
                                                        "gif" -> "image/gif"
                                                        else -> "application/octet-stream"
                                                    }
                                                    MediaItem(mimeType = mime, base64Data = Base64.encodeToString(bytes, Base64.NO_WRAP), fileName = file.name)
                                                }.getOrNull()
                                            }
                                        }
                                        attachedFiles = restored
                                        if (restored.isEmpty() && attachmentNames.isNotEmpty()) {
                                            archivedAttachmentNames = attachmentNames
                                            attachmentNames = emptyList()
                                            attachmentPaths = emptyList()
                                        } else if (restored.size != attachmentNames.size) {
                                            error = "Some saved attachments could not be restored. Please reattach missing files."
                                        }
                                    }
                                }, modifier = Modifier.weight(1f)) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Text(session.title, maxLines = 1)
                                        Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(session.createdAt)), style = MaterialTheme.typography.labelSmall, color = Slate400)
                                    }
                                }
                                IconButton(onClick = {
                                    WorkspaceSessionStore.delete(context, workspaceKey, session.id)
                                    savedSessions = WorkspaceSessionStore.load(context, workspaceKey)
                                }) { Icon(Icons.Default.Delete, "Delete saved meeting", tint = Slate400) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showHistory = false }) { Text("Close") } }
        )
    }
}


private fun extractMeetingDocxText(docxBytes: ByteArray): String {
    java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(docxBytes)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.name == "word/document.xml") {
                return zip.readBytes().toString(Charsets.UTF_8)
                    .replace(Regex("</w:p>"), "\\n")
                    .replace(Regex("<[^>]+>"), " ")
                    .replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&quot;", "\\\"")
                    .replace("&apos;", "'")
                    .replace(Regex("[ \\t]+"), " ")
                    .trim()
            }
            zip.closeEntry()
        }
    }
    throw IllegalStateException("The selected Word document could not be read.")
}
