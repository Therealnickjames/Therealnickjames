package com.jackassistant.app.data.repository

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.jackassistant.app.data.classifier.NoteClassifier
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Smart Markdown filing store.
 *
 * Writes each note as a .md file under:
 *   filesDir/smart_notes/<topic>/<yyyy>/<MM>/<timestamp>_<slug>.md
 *
 * Also keeps a lightweight JSON index for fast search by date/topic/query.
 */
class MarkdownNoteStore(
    appContext: Context,
    private val gson: Gson = Gson(),
    private val tag: String = "MarkdownNoteStore",
) {

    data class SaveResult(
        val filePath: String,
        val topic: String,
    )

    data class IndexEntry(
        val id: String,
        val timestamp: Long,
        val isoDate: String,
        val topic: String,
        val type: String,
        val tags: List<String>,
        val transcriptInPreview: String,
        val transcriptOutPreview: String,
        val filePath: String,
    )

    private val appContext = appContext.applicationContext
    private val rootDir = File(this.appContext.filesDir, "smart_notes")
    private val indexFile = File(rootDir, "index.json")
    private val lock = Any()

    private val dateFolderFormatter = DateTimeFormatter.ofPattern("yyyy/MM", Locale.US)
    private val fileTimestampFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
    private val isoFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    init {
        if (!rootDir.exists()) rootDir.mkdirs()
    }

    fun saveNote(
        transcriptIn: String,
        transcriptOut: String,
        timestamp: Long = System.currentTimeMillis(),
    ): SaveResult {
        val note = NoteClassifier.createClassifiedNote(
            transcriptIn = transcriptIn,
            transcriptOut = transcriptOut,
            timestamp = timestamp,
        )

        val tags = decodeTags(note.tags)
        val topic = chooseTopic(tags = tags, type = note.type)
        val safeTopic = sanitizePathToken(topic)

        val instant = Instant.ofEpochMilli(timestamp)
        val zoned = instant.atZone(ZoneId.systemDefault())

        val subDir = File(rootDir, "$safeTopic/${zoned.format(dateFolderFormatter)}")
        if (!subDir.exists() && !subDir.mkdirs()) {
            throw IllegalStateException("Failed to create markdown note directory: ${subDir.absolutePath}")
        }

        val slug = sanitizePathToken(transcriptIn.take(48).ifBlank { "voice-note" })
            .ifBlank { "voice-note" }
        val fileName = "${zoned.format(fileTimestampFormatter)}_$slug.md"
        val file = File(subDir, fileName)

        file.writeText(
            buildMarkdown(
                id = file.nameWithoutExtension,
                timestamp = timestamp,
                isoDate = zoned.format(isoFormatter),
                topic = topic,
                type = note.type,
                tags = tags,
                transcriptIn = transcriptIn,
                transcriptOut = transcriptOut,
            ),
        )

        val entry = IndexEntry(
            id = file.nameWithoutExtension,
            timestamp = timestamp,
            isoDate = zoned.format(isoFormatter),
            topic = topic,
            type = note.type,
            tags = tags,
            transcriptInPreview = transcriptIn.trim().take(200),
            transcriptOutPreview = transcriptOut.trim().take(220),
            filePath = file.absolutePath,
        )

        updateIndex(entry)

        Log.d(tag, "Markdown note saved: ${file.absolutePath}")
        return SaveResult(filePath = file.absolutePath, topic = topic)
    }

    fun search(
        query: String? = null,
        topic: String? = null,
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        limit: Int = 200,
    ): List<IndexEntry> {
        val q = query?.trim()?.lowercase(Locale.US).orEmpty()
        val topicNorm = topic?.trim()?.lowercase(Locale.US)
        val start = startTimeMs ?: Long.MIN_VALUE
        val end = endTimeMs ?: Long.MAX_VALUE

        return loadIndex()
            .asSequence()
            .filter { it.timestamp in start..end }
            .filter { e ->
                if (topicNorm.isNullOrBlank()) true else e.topic.lowercase(Locale.US) == topicNorm
            }
            .filter { e ->
                if (q.isBlank()) return@filter true
                val hay = buildString {
                    append(e.topic)
                    append(' ')
                    append(e.type)
                    append(' ')
                    append(e.tags.joinToString(" "))
                    append(' ')
                    append(e.transcriptInPreview)
                    append(' ')
                    append(e.transcriptOutPreview)
                }.lowercase(Locale.US)
                hay.contains(q)
            }
            .sortedByDescending { it.timestamp }
            .take(limit.coerceAtLeast(1))
            .toList()
    }

    fun listTopics(limit: Int = 200): List<String> {
        return loadIndex()
            .asSequence()
            .map { it.topic }
            .distinct()
            .take(limit.coerceAtLeast(1))
            .toList()
    }

    private fun updateIndex(newEntry: IndexEntry) {
        synchronized(lock) {
            val all = loadIndex().toMutableList()
            all.removeAll { it.id == newEntry.id }
            all.add(newEntry)

            val sorted = all.sortedByDescending { it.timestamp }
            indexFile.writeText(gson.toJson(sorted))
        }
    }

    private fun loadIndex(): List<IndexEntry> {
        synchronized(lock) {
            if (!indexFile.exists()) return emptyList()
            return try {
                val json = indexFile.readText()
                if (json.isBlank()) return emptyList()
                val type = object : TypeToken<List<IndexEntry>>() {}.type
                gson.fromJson<List<IndexEntry>>(json, type).orEmpty()
            } catch (t: Throwable) {
                Log.w(tag, "Failed to load markdown index", t)
                emptyList()
            }
        }
    }

    private fun decodeTags(tagsJson: String): List<String> {
        if (tagsJson.isBlank()) return emptyList()
        return try {
            val type = object : TypeToken<List<String>>() {}.type
            gson.fromJson<List<String>>(tagsJson, type)
                .orEmpty()
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun chooseTopic(tags: List<String>, type: String): String {
        val generic = setOf(
            "note", "question", "task", "reminder", "conversation", "voice", "jack", "assistant",
        )

        val candidate = tags.firstOrNull { it.lowercase(Locale.US) !in generic }
        return candidate ?: type.ifBlank { "general" }
    }

    private fun sanitizePathToken(raw: String): String {
        return raw
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9._-]+"), "-")
            .replace(Regex("-{2,}"), "-")
            .trim('-')
            .take(60)
    }

    private fun buildMarkdown(
        id: String,
        timestamp: Long,
        isoDate: String,
        topic: String,
        type: String,
        tags: List<String>,
        transcriptIn: String,
        transcriptOut: String,
    ): String {
        val safeIn = transcriptIn.trimEnd()
        val safeOut = transcriptOut.trimEnd()
        val tagsYaml = if (tags.isEmpty()) "[]" else tags.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }

        return buildString {
            appendLine("---")
            appendLine("id: \"$id\"")
            appendLine("timestamp_ms: $timestamp")
            appendLine("date: \"$isoDate\"")
            appendLine("topic: \"$topic\"")
            appendLine("type: \"$type\"")
            appendLine("tags: $tagsYaml")
            appendLine("---")
            appendLine()
            appendLine("# Jack Note")
            appendLine()
            appendLine("## User")
            appendLine(safeIn)
            appendLine()
            appendLine("## Jack")
            appendLine(safeOut)
            appendLine()
        }
    }
}
