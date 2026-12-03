package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.AskScreenApp
import com.example.ui.theme.*

private data class WorkTask(
    val title: String,
    val description: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val instructions: String = description
)

@Composable
fun WorkCentreScreen(onOpenAssistant: () -> Unit) {
    val prefs = remember { AskScreenApp.instance.preferencesManager }
    val tasks = listOf(
        WorkTask("General Data Annotation", "Label, classify and review data using the task guidelines.", Icons.Default.Dataset),
        WorkTask("Image Annotation", "Image classification, bounding-box guidance and visual labeling.", Icons.Default.Image),
        WorkTask("Video Annotation", "Review video clips, identify events and label frames or sequences.", Icons.Default.VideoLibrary),
        WorkTask("Audio Annotation", "Audio labeling, speaker identification and sound-event review.", Icons.Default.GraphicEq),
        WorkTask("Text Annotation", "Text classification, entity tagging, sentiment and content labeling.", Icons.Default.TextFields),
        WorkTask("AI Training & Evaluation", "Evaluate AI responses, check accuracy and apply scoring rubrics.", Icons.Default.FactCheck),
        WorkTask("Transcription & Translation", "Transcribe audio and translate text while following supplied guidelines.", Icons.Default.Subtitles),
        WorkTask("Research & Information Review", "Research questions, compare sources and organize findings.", Icons.Default.Search),
        WorkTask("Virtual Assistant", "Emails, scheduling, document preparation and routine administration.", Icons.Default.SupportAgent),
        WorkTask("Customer Support", "Draft helpful replies, classify requests and resolve customer issues.", Icons.Default.HeadsetMic),
        WorkTask(
            "Understand Work",
            "Turn a job description, project brief or task guideline into a clear action plan.",
            Icons.Default.Work,
            instructions = """Act as my work-instructions analyst. When I provide a job description, project brief, task guideline or client instruction:
1. Explain the objective in plain language.
2. Break the work into clear, ordered steps.
3. List the expected deliverables and required format.
4. Identify tools, rules, constraints and deadlines explicitly mentioned.
5. Explain the quality criteria and common mistakes to avoid.
6. Create a practical checklist I can follow.
7. Separate facts stated in the brief from assumptions. Never invent requirements.
If essential information is missing, ask one focused clarification question."""
        )
    )
    var selected by remember { mutableStateOf<WorkTask?>(null) }
    var customTitle by remember { mutableStateOf(prefs.specificTaskTitle) }
    var customDescription by remember { mutableStateOf(prefs.specificTaskDescription) }

    Column(
        Modifier.fillMaxSize().background(Slate950).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("DOMINION WORK CENTRE", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("Choose a work category to prepare its task instructions. These tools are part of the app; no subscription or checkout is required to select a task.", color = Slate300, fontSize = 12.sp)
        Card(colors = CardDefaults.cardColors(containerColor = Slate900), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("NORMAL AI", color = ElectricCyan, fontWeight = FontWeight.Bold)
                Text("Use AskScreen for general questions without a task-specific instruction.", color = Slate300, fontSize = 12.sp)
                OutlinedButton(onClick = {
                    prefs.isSpecificTaskEnabled = false
                    onOpenAssistant()
                }, modifier = Modifier.fillMaxWidth()) { Text("Continue with Normal AI") }
            }
        }
        Text("WORK TASKS", color = Slate400, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        tasks.forEach { task ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Slate900),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(task.icon, contentDescription = null, tint = ElectricCyan, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(task.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text(task.description, color = Slate400, fontSize = 11.sp)
                    }
                    TextButton(onClick = {
                        selected = task
                        customTitle = task.title
                        customDescription = task.instructions
                    }) { Text("Select") }
                }
            }
        }
        selected?.let { task ->
            Card(colors = CardDefaults.cardColors(containerColor = Slate900), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("TASK SETUP", color = ElectricCyan, fontWeight = FontWeight.Bold)
                    OutlinedTextField(value = customTitle, onValueChange = { customTitle = it.take(120) }, modifier = Modifier.fillMaxWidth(), label = { Text("Task name") }, singleLine = true)
                    OutlinedTextField(value = customDescription, onValueChange = { customDescription = it.take(6000) }, modifier = Modifier.fillMaxWidth(), label = { Text("Instructions") }, minLines = 3)
                    Button(onClick = {
                        prefs.specificTaskTitle = customTitle
                        prefs.specificTaskDescription = customDescription
                        prefs.isSpecificTaskEnabled = true
                        onOpenAssistant()
                    }, modifier = Modifier.fillMaxWidth(), enabled = customTitle.isNotBlank()) { Text("Save and open Specific Task") }
                }
            }
        }
    }
}
