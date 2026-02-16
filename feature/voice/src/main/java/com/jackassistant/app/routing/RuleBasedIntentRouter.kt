package com.jackassistant.app.routing

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

/**
 * Lightweight, low-latency intent router used during partial transcript streaming.
 */
class RuleBasedIntentRouter(
    context: Context,
) : IntentRouter {

    private val prefs: SharedPreferences = RoutingSettings.prefs(context.applicationContext)

    override fun onPartialTranscript(partial: String, isFinal: Boolean): RoutingDecision {
        val config = RoutingSettings.load(prefs)

        val text = partial
            .lowercase(Locale.US)
            .replace(Regex("\\s+"), " ")
            .trim()

        if (text.isBlank()) {
            return RoutingDecision(
                path = RoutingPath.UNDECIDED,
                confidence = 0f,
                detectedIntent = null,
                shouldPrewarm = false,
            )
        }

        if (config.fastMathEnabled && isMathIntent(text)) {
            return RoutingDecision(
                path = RoutingPath.FAST,
                confidence = config.fastMathConfidence,
                detectedIntent = "math",
                shouldPrewarm = false,
            )
        }

        if (config.fastTimeEnabled && isTimeIntent(text)) {
            return RoutingDecision(
                path = RoutingPath.FAST,
                confidence = config.fastTimeConfidence,
                detectedIntent = "time",
                shouldPrewarm = false,
            )
        }

        if (config.fastDateEnabled && isDateIntent(text)) {
            return RoutingDecision(
                path = RoutingPath.FAST,
                confidence = config.fastDateConfidence,
                detectedIntent = "date",
                shouldPrewarm = false,
            )
        }

        if (config.fastWeatherEnabled && isWeatherIntent(text)) {
            return RoutingDecision(
                path = RoutingPath.FAST,
                confidence = config.fastWeatherConfidence,
                detectedIntent = "weather",
                shouldPrewarm = false,
            )
        }

        if (config.fastNoteReadbackEnabled && isNoteReadbackIntent(text)) {
            return RoutingDecision(
                path = RoutingPath.FAST,
                confidence = config.fastNoteReadbackConfidence,
                detectedIntent = "note_readback",
                shouldPrewarm = false,
            )
        }

        if (config.fastNoteReadbackEnabled && isNoteReadbackNavigationIntent(text)) {
            return RoutingDecision(
                path = RoutingPath.FAST,
                confidence = config.fastNoteReadbackConfidence,
                detectedIntent = "note_readback_nav",
                shouldPrewarm = false,
            )
        }

        if (isShareConversationIntent(text)) {
            return RoutingDecision(
                path = RoutingPath.FAST,
                confidence = config.fastNoteReadbackConfidence,
                detectedIntent = "share_last_conversation",
                shouldPrewarm = false,
            )
        }

        // Strong indicators for complex requests; trigger prewarm as soon as we suspect FULL path.
        if (isLikelyComplexIntent(text)) {
            return RoutingDecision(
                path = RoutingPath.FULL,
                confidence = if (isFinal) config.complexFinalConfidence else config.complexPartialConfidence,
                detectedIntent = "complex",
                shouldPrewarm = config.prewarmOnComplex,
            )
        }

        return RoutingDecision(
            path = if (isFinal) RoutingPath.FULL else RoutingPath.UNDECIDED,
            confidence = if (isFinal) config.defaultFinalConfidence else config.defaultPartialConfidence,
            detectedIntent = null,
            shouldPrewarm = !isFinal && config.prewarmOnUndecidedPartial,
        )
    }

    private fun isTimeIntent(text: String): Boolean {
        return text.contains("what time") ||
            text.contains("time is it") ||
            text == "time" ||
            text.contains("current time")
    }

    private fun isDateIntent(text: String): Boolean {
        return text.contains("what date") ||
            text.contains("today's date") ||
            text.contains("day is it") ||
            text == "date" ||
            text.contains("what day")
    }

    private fun isWeatherIntent(text: String): Boolean {
        return text.contains("weather") ||
            text.contains("temperature") ||
            text.contains("rain") ||
            text.contains("forecast")
    }

    private fun isMathIntent(text: String): Boolean {
        return text.contains("plus") ||
            text.contains("minus") ||
            text.contains("times") ||
            text.contains("multiplied") ||
            text.contains("divided") ||
            text.contains("calculate") ||
            text.contains("what is") && Regex(".*\\d.*").matches(text)
    }

    private fun isLikelyComplexIntent(text: String): Boolean {
        val keywords = listOf(
            "research",
            "compare",
            "explain",
            "write",
            "draft",
            "plan",
            "create",
            "summarize",
            "analyze",
            "step by step",
        )
        return keywords.any { text.contains(it) }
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
}
