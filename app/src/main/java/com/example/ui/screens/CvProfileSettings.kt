package com.example.ui.screens

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.AskScreenApp
import com.example.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun CvProfileSettings() {
    val context = LocalContext.current
    val prefs = remember { AskScreenApp.instance.preferencesManager }
    val scope = rememberCoroutineScope()
    var cvName by remember { mutableStateOf(prefs.cvFileName) }
    var busy by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                busy = true
                errorMessage = ""
                try {
                    val saved = withContext(Dispatchers.IO) {
                        val mime = context.contentResolver.getType(uri).orEmpty()
                        val name = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                            val index = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (index >= 0 && c.moveToFirst()) c.getString(index) else null
                        } ?: "my-cv"
                        val allowed = mime in setOf(
                            "application/pdf",
                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                            "image/jpeg", "image/png"
                        ) || name.substringAfterLast('.', "").lowercase() in setOf("pdf", "docx", "jpg", "jpeg", "png")
                        require(allowed) { "Choose a PDF, DOCX, JPG or PNG CV." }
                        val target = File(context.filesDir, "user-cv-reference")
                        val input = context.contentResolver.openInputStream(uri)
                            ?: kotlin.error("Could not open the selected CV.")
                        input.use { source -> target.outputStream().use { sink -> source.copyTo(sink) } }
                        require(target.length() in 1..(10L * 1024L * 1024L)) { "CV must be smaller than 10 MB." }
                        Triple(target.name, name, mime.ifBlank {
                            when (name.substringAfterLast('.', "").lowercase()) {
                                "pdf" -> "application/pdf"
                                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                                "jpg", "jpeg" -> "image/jpeg"
                                "png" -> "image/png"
                                else -> "application/octet-stream"
                            }
                        })
                    }
                    prefs.cvFileName = saved.second
                    prefs.cvMimeType = saved.third
                    cvName = saved.second
                    Toast.makeText(context, "CV saved on this device.", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    errorMessage = e.message ?: "Could not save CV."
                    Toast.makeText(context, errorMessage, Toast.LENGTH_LONG).show()
                } finally { busy = false }
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Slate900,
        border = BorderStroke(1.dp, Slate800)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Description, null, tint = ElectricCyan, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("CV / Resume Reference", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = androidx.compose.ui.graphics.Color.White)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Upload your CV once. When Specific Task Mode is ON, AskScreen can refer to it when preparing interview answers, introductions, application responses and other task-related replies.",
                fontSize = 11.sp, color = Slate300, lineHeight = 16.sp
            )
            Spacer(Modifier.height(10.dp))
            if (cvName.isNotBlank()) {
                Text("Saved CV: $cvName", fontSize = 12.sp, color = ElectricCyan, fontWeight = FontWeight.SemiBold)
                Text("Stored privately on this device. It is attached to AI requests only when Specific Task Mode is enabled.", fontSize = 10.sp, color = Slate400)
            } else {
                Text("No CV uploaded yet.", fontSize = 12.sp, color = Slate400)
            }
            if (errorMessage.isNotBlank()) Text(errorMessage, color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { picker.launch(arrayOf("application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "image/jpeg", "image/png")) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.UploadFile, null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (busy) "Saving…" else if (cvName.isBlank()) "Upload CV" else "Replace CV")
                }
                if (cvName.isNotBlank()) {
                    OutlinedButton(onClick = {
                        File(context.filesDir, "user-cv-reference").delete()
                        prefs.cvFileName = ""
                        prefs.cvMimeType = ""
                        cvName = ""
                        Toast.makeText(context, "Saved CV removed from this device.", Toast.LENGTH_SHORT).show()
                    }, enabled = !busy) {
                        Icon(Icons.Default.Delete, contentDescription = "Remove CV")
                    }
                }
            }
        }
    }
}
