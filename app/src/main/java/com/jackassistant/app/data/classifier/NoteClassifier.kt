package com.jackassistant.app.data.classifier

import com.google.gson.Gson
import com.jackassistant.app.data.db.NoteEntity
import java.util.Locale

/**
 * Wave-2: rule-based note classifier.
 *
 * - question: what/how/why (+ '?' heuristic)
 * - note: remember / note to self
 * - reminder: remind me
 * - task: i need to / todo
 */
object NoteClassifier {

    data class ClassificationResult(
        val type: String,
        val tags: List<String>,
    )

    private val gson = Gson()

    fun classify(transcript: String): ClassificationResult {
        val raw = transcript.trim()
        val t = raw.lowercase(Locale.US)

        val type = when {
            // Explicit phrases first
            t.contains("remind me") || t.contains("reminder") -> "reminder"
            t.contains("i need to") || t.contains("todo") || t.contains("to-do") -> "task"
            t.contains("note to self") || t.contains("remember") -> "note"

            // Question heuristic
            t.contains("what ") || t.contains("how ") || t.contains("why ") || t.endsWith("?") || t.contains("?") -> "question"

            else -> "note"
        }

        val tags = generateTags(raw, type)

        return ClassificationResult(
            type = type,
            tags = tags,
        )
    }

    fun createClassifiedNote(
        transcriptIn: String,
        transcriptOut: String,
        timestamp: Long = System.currentTimeMillis(),
    ): NoteEntity {
        val result = classify(transcriptIn)
        val tags = (result.tags + generateTags(transcriptOut, result.type)).distinct().take(10)

        return NoteEntity(
            timestamp = timestamp,
            transcriptIn = transcriptIn,
            transcriptOut = transcriptOut,
            type = result.type,
            tags = gson.toJson(tags),
        )
    }

    private fun generateTags(text: String, type: String): List<String> {
        if (text.isBlank()) return listOf(type)

        val stop = STOPWORDS
        val cleaned = text
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\s]"), " ")

        val tokens = cleaned
            .split(Regex("\\s+"))
            .map { it.trim() }
            .filter { it.length >= 4 }
            .filterNot { it in stop }

        // naive frequency ranking
        val freq = linkedMapOf<String, Int>()
        tokens.forEach { tok ->
            freq[tok] = (freq[tok] ?: 0) + 1
        }

        val top = freq.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key }
            .take(5)

        return (listOf(type) + top).distinct()
    }

    private val STOPWORDS: Set<String> = setOf(
        "this", "that", "with", "from", "have", "just", "like", "will", "your", "youre",
        "about", "what", "when", "where", "which", "would", "could", "should",
        "into", "then", "than", "them", "they", "there", "their", "been", "being",
        "dont", "does", "doesnt", "did", "didnt", "cant", "cannot", "wont",
        "need", "todo", "note", "self", "remember", "remind",
        "jack", "assistant",
    )
}
