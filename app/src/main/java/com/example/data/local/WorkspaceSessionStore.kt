package com.example.data.local

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class WorkspaceSavedSession(
    val id: String,
    val title: String,
    val primaryText: String,
    val secondaryText: String,
    val attachmentNames: String = "",
    val createdAt: Long
)

/** Small, device-local archive for saved Interview and Meeting work sessions. */
object WorkspaceSessionStore {
    private const val PREFS = "askscreen_workspace_sessions"

    fun load(context: Context, workspace: String): List<WorkspaceSavedSession> {
        return runCatching {
            val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("sessions_$workspace", "[]") ?: "[]"
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                WorkspaceSavedSession(
                    id = item.optString("id"),
                    title = item.optString("title"),
                    primaryText = item.optString("primaryText"),
                    secondaryText = item.optString("secondaryText"),
                    attachmentNames = item.optString("attachmentNames"),
                    createdAt = item.optLong("createdAt")
                )
            }.sortedByDescending { it.createdAt }
        }.getOrDefault(emptyList())
    }


    fun delete(context: Context, workspace: String, sessionId: String) {
        val remaining = load(context, workspace).filterNot { it.id == sessionId }
        val array = JSONArray()
        remaining.forEach { session ->
            array.put(JSONObject().apply {
                put("id", session.id)
                put("title", session.title)
                put("primaryText", session.primaryText)
                put("secondaryText", session.secondaryText)
                put("attachmentNames", session.attachmentNames)
                put("createdAt", session.createdAt)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("sessions_$workspace", array.toString()).apply()
    }

    fun save(
        context: Context,
        workspace: String,
        title: String,
        primaryText: String,
        secondaryText: String,
        attachmentNames: String = "",
        sessionId: String? = null
    ): String {
        if (primaryText.isBlank() && secondaryText.isBlank()) return sessionId.orEmpty()
        val existing = load(context, workspace)
        val now = System.currentTimeMillis()
        val previous = existing.firstOrNull { it.id == sessionId }
        val entry = WorkspaceSavedSession(
            id = sessionId ?: UUID.randomUUID().toString(),
            title = title.take(100).ifBlank { "Saved session" },
            primaryText = primaryText.take(120_000),
            secondaryText = secondaryText.take(120_000),
            attachmentNames = attachmentNames.take(2_000),
            createdAt = previous?.createdAt ?: now
        )
        val updated = listOf(entry) + existing.filterNot { it.id == entry.id }
        val array = JSONArray()
        updated.take(30).forEach { session ->
            array.put(JSONObject().apply {
                put("id", session.id)
                put("title", session.title)
                put("primaryText", session.primaryText)
                put("secondaryText", session.secondaryText)
                put("attachmentNames", session.attachmentNames)
                put("createdAt", session.createdAt)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("sessions_$workspace", array.toString()).apply()
        return entry.id
    }
}
