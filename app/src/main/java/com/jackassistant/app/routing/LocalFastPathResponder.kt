package com.jackassistant.app.routing

import android.content.Context
import android.content.Intent
import com.jackassistant.app.data.repository.MarkdownNoteStore
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.time.format.DateTimeFormatter
import java.util.Locale

class LocalFastPathResponder(
    private val appContext: Context,
    private val markdownNoteStore: MarkdownNoteStore,
) {

    private data class TimeRange(
        val label: String,
        val startMs: Long,
        val endMs: Long,
    )

    private var lastReadbackEntries: List<MarkdownNoteStore.IndexEntry> = emptyList()
    private var lastReadbackCursor: Int = 0
    private var lastReadbackRangeLabel: String = "recent history"
    private var lastReadbackTopic: String? = null

    fun tryRespond(transcript: String, detectedIntent: String?): String? {
        val normalized = transcript
            .lowercase(Locale.US)
            .replace(Regex("\\s+"), " ")
            .trim()

        return when {
            detectedIntent == "time" || isTimeIntent(normalized) -> {
                val now = LocalDateTime.now()
                "It's ${now.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))}."
            }

            detectedIntent == "date" || isDateIntent(normalized) -> {
                val today = LocalDate.now()
                "Today is ${today.format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US))}."
            }

            detectedIntent == "math" || isMathIntent(normalized) -> {
                resolveMath(normalized)
            }

            detectedIntent == "weather" || isWeatherIntent(normalized) -> {
                "I can't fetch live weather locally yet. I can still use the cloud path if you want a full forecast."
            }

            detectedIntent == "note_readback" || isNoteReadbackIntent(normalized) -> {
                resolveNoteReadback(normalized)
            }

            detectedIntent == "note_readback_nav" || isNoteReadbackNavigationIntent(normalized) -> {
                resolveNoteReadbackNavigation(normalized)
            }

            detectedIntent == "share_last_conversation" || isShareConversationIntent(normalized) -> {
                resolveShareLastConversation()
            }

            else -> null
        }
    }

    private fun resolveShareLastConversation(): String {
        val latest = markdownNoteStore.search(limit = 1).firstOrNull()
            ?: return "I can't find a recent conversation to share yet."

        val shareText = buildString {
            appendLine("Jack conversation")
            appendLine("Topic: ${latest.topic}")
            appendLine("Date: ${latest.isoDate}")
            appendLine()
            appendLine("You: ${latest.transcriptInPreview}")
            appendLine()
            appendLine("Jack: ${latest.transcriptOutPreview}")
        }.trim()

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Jack conversation")
            putExtra(Intent.EXTRA_TEXT, shareText)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(shareIntent, "Share last conversation").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(chooser)

        return "Opened share sheet for your latest conversation."
    }

    private fun resolveNoteReadback(normalized: String): String {
        val range = parseRange(normalized)
        val topic = parseTopicHint(normalized)

        val entries = markdownNoteStore.search(
            query = null,
            topic = topic,
            startTimeMs = range?.startMs,
            endTimeMs = range?.endMs,
            limit = 12,
        )

        if (entries.isEmpty()) {
            clearReadbackState()
            val period = range?.label ?: "that period"
            return if (topic != null) {
                "I couldn't find any $topic notes for $period."
            } else {
                "I couldn't find any notes for $period."
            }
        }

        lastReadbackEntries = entries
        lastReadbackRangeLabel = range?.label ?: "recent history"
        lastReadbackTopic = topic

        val header = buildString {
            append("I found ")
            append(entries.size)
            append(" note")
            if (entries.size != 1) append('s')
            if (topic != null) {
                append(" about ")
                append(topic)
            }
            append(" from ")
            append(lastReadbackRangeLabel)
            append('.')
        }

        val batchSize = minOf(3, entries.size)
        lastReadbackCursor = batchSize

        val details = entries.take(batchSize).mapIndexed { idx, e ->
            val t = e.transcriptInPreview.ifBlank { e.transcriptOutPreview }.ifBlank { "(empty note)" }
            "${idx + 1}. ${t.take(120)}"
        }

        val hasMore = entries.size > batchSize
        val tailHint = if (hasMore) " Say next note for more." else ""
        return "$header ${details.joinToString(" ")}$tailHint"
    }

    private fun resolveNoteReadbackNavigation(command: String): String {
        val entries = lastReadbackEntries
        if (entries.isEmpty()) {
            return "I don't have an active note readback yet. Say, read my notes from this morning."
        }

        val text = command.lowercase(Locale.US)

        if (isStartOverCommand(text)) {
            lastReadbackCursor = 0
            return "Starting over. ${readNextEntryText()}"
        }

        if (isRepeatCommand(text)) {
            if (lastReadbackCursor <= 0) {
                return "I haven't read one yet. Say next note."
            }

            val idx = (lastReadbackCursor - 1).coerceIn(0, entries.lastIndex)
            val noteText = entries[idx].transcriptInPreview
                .ifBlank { entries[idx].transcriptOutPreview }
                .ifBlank { "(empty note)" }
            val remaining = entries.size - lastReadbackCursor
            val tail = if (remaining > 0) " Say next note for $remaining more." else ""
            return "Repeating. ${noteText.take(160)}$tail"
        }

        if (lastReadbackCursor >= entries.size) {
            return "That's all your notes from ${lastReadbackRangeLabel}."
        }

        return readNextEntryText()
    }

    private fun parseRange(text: String): TimeRange? {
        val zone = ZoneId.systemDefault()
        val now = LocalDateTime.now(zone)

        return when {
            text.contains("this morning") || text.contains("morning") -> {
                val start = now.toLocalDate().atTime(LocalTime.of(5, 0))
                val nominalEnd = now.toLocalDate().atTime(LocalTime.NOON)
                val end = if (now.isBefore(nominalEnd)) now else nominalEnd
                TimeRange("this morning", start.atZone(zone).toInstant().toEpochMilli(), end.atZone(zone).toInstant().toEpochMilli())
            }

            text.contains("this afternoon") || text.contains("afternoon") -> {
                val start = now.toLocalDate().atTime(LocalTime.NOON)
                val nominalEnd = now.toLocalDate().atTime(LocalTime.of(18, 0))
                val end = if (now.isBefore(nominalEnd)) now else nominalEnd
                TimeRange("this afternoon", start.atZone(zone).toInstant().toEpochMilli(), end.atZone(zone).toInstant().toEpochMilli())
            }

            text.contains("yesterday") -> {
                val d = now.toLocalDate().minusDays(1)
                val start = d.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = d.atTime(LocalTime.MAX).atZone(zone).toInstant().toEpochMilli()
                TimeRange("yesterday", start, end)
            }

            text.contains("this week") -> {
                val monday = now.toLocalDate().with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
                val start = monday.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = now.atZone(zone).toInstant().toEpochMilli()
                TimeRange("this week", start, end)
            }

            text.contains("today") -> {
                val start = now.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
                val end = now.atZone(zone).toInstant().toEpochMilli()
                TimeRange("today", start, end)
            }

            else -> null
        }
    }

    private fun parseTopicHint(text: String): String? {
        val aboutMatch = Regex("about\\s+([a-z0-9- ]{2,30})").find(text)
        val topic = aboutMatch?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
        return topic?.replace(Regex("\\s+"), " ")
    }

    private fun resolveMath(text: String): String? {
        val cleaned = text
            .replace("what is", "")
            .replace("calculate", "")
            .replace("please", "")
            .replace("?", "")
            .trim()

        val opRegex = Regex("(-?\\d+(?:\\.\\d+)?)\\s*(plus|minus|times|multiplied by|x|\\*|divided by|over|/|÷)\\s*(-?\\d+(?:\\.\\d+)?)")
        val match = opRegex.find(cleaned) ?: return null

        val left = match.groupValues[1].toBigDecimalOrNull() ?: return null
        val operator = match.groupValues[2]
        val right = match.groupValues[3].toBigDecimalOrNull() ?: return null

        val result = when (operator) {
            "plus" -> left + right
            "minus" -> left - right
            "times", "multiplied by", "x", "*" -> left * right
            "divided by", "over", "/", "÷" -> {
                if (right.compareTo(BigDecimal.ZERO) == 0) {
                    return "I can't divide by zero."
                }
                left.divide(right, MathContext.DECIMAL64)
            }

            else -> return null
        }

        return "That's ${result.stripTrailingZeros().toPlainString()}."
    }

    private fun isTimeIntent(text: String): Boolean {
        return text.contains("what time") || text.contains("time is it") || text == "time"
    }

    private fun isDateIntent(text: String): Boolean {
        return text.contains("what date") || text.contains("what day") || text.contains("today's date")
    }

    private fun isWeatherIntent(text: String): Boolean {
        return text.contains("weather") || text.contains("temperature") || text.contains("forecast")
    }

    private fun isMathIntent(text: String): Boolean {
        return text.contains("plus") || text.contains("minus") || text.contains("times") ||
            text.contains("multiplied") || text.contains("divided") || text.contains("calculate")
    }

    private fun isNoteReadbackIntent(text: String): Boolean {
        val hasReadVerb = text.contains("read") || text.contains("recap") || text.contains("review")
        val hasNoteTarget = text.contains("note") || text.contains("notes")
        val hasTimeHint = text.contains("this morning") ||
            text.contains("today") ||
            text.contains("yesterday") ||
            text.contains("this week")

        return (hasReadVerb && hasNoteTarget) ||
            (text.contains("read me back") && hasNoteTarget) ||
            (hasNoteTarget && hasTimeHint)
    }

    private fun isNoteReadbackNavigationIntent(text: String): Boolean {
        return text.contains("next note") ||
            text.contains("read next") ||
            text.contains("read more") ||
            text.contains("skip note") ||
            text.contains("next one") ||
            text.contains("repeat last") ||
            text.contains("repeat that") ||
            text.contains("say that again") ||
            text.contains("start over") ||
            text.contains("from the top") ||
            text == "next" ||
            text == "skip" ||
            text == "repeat"
    }

    private fun isShareConversationIntent(text: String): Boolean {
        val hasShareVerb = text.contains("share") || text.contains("send")
        val hasConversationTarget =
            text.contains("last conversation") ||
                text.contains("latest conversation") ||
                text.contains("this conversation") ||
                text.contains("last chat") ||
                text.contains("latest chat")

        return hasShareVerb && hasConversationTarget
    }

    private fun isRepeatCommand(text: String): Boolean {
        return text.contains("repeat last") ||
            text.contains("repeat that") ||
            text.contains("say that again") ||
            text == "repeat"
    }

    private fun isStartOverCommand(text: String): Boolean {
        return text.contains("start over") || text.contains("from the top")
    }

    private fun readNextEntryText(): String {
        val entries = lastReadbackEntries
        if (lastReadbackCursor >= entries.size) {
            return "That's all your notes from ${lastReadbackRangeLabel}."
        }

        val next = entries[lastReadbackCursor]
        lastReadbackCursor++

        val spoken = next.transcriptInPreview.ifBlank { next.transcriptOutPreview }.ifBlank { "(empty note)" }
        val remaining = entries.size - lastReadbackCursor
        val tail = if (remaining > 0) " Say next note for $remaining more." else " That's the last one."
        return "Next note. ${spoken.take(160)}$tail"
    }

    private fun clearReadbackState() {
        lastReadbackEntries = emptyList()
        lastReadbackCursor = 0
        lastReadbackRangeLabel = "recent history"
        lastReadbackTopic = null
    }
}
