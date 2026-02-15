package com.jackassistant.app.routing

/**
 * Smart Routing (Week-1 hook).
 *
 * A lightweight tap-point that observes partial/final transcripts and returns a routing decision.
 * Week-1 default implementation always routes FULL (Claude).
 */
interface IntentRouter {
    fun onPartialTranscript(partial: String, isFinal: Boolean): RoutingDecision
}

enum class RoutingPath {
    FAST,
    FULL,
    UNDECIDED,
}

data class RoutingDecision(
    val path: RoutingPath,        // FAST, FULL, UNDECIDED
    val confidence: Float,
    val detectedIntent: String?,
    val shouldPrewarm: Boolean,
)

/** Week-1 stub: everything goes to FULL LLM path. */
class DefaultIntentRouter : IntentRouter {
    override fun onPartialTranscript(partial: String, isFinal: Boolean): RoutingDecision {
        return RoutingDecision(
            path = RoutingPath.FULL,
            confidence = 0f,
            detectedIntent = null,
            shouldPrewarm = false,
        )
    }
}
