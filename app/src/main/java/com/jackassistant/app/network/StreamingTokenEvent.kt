package com.jackassistant.app.network

/**
 * Emitted during LLM streaming to support live token rendering in the UI.
 *
 * Notes:
 * - [timestamp] is [android.os.SystemClock.elapsedRealtimeNanos] for monotonic timing.
 * - [chunk] is optional; implementations may provide the full accumulated text so far.
 */
data class StreamingTokenEvent(
    val messageId: Long,
    val token: String,
    val chunk: String?,
    val timestamp: Long, // elapsedRealtimeNanos
    val sequenceId: Int,
    val isComplete: Boolean,
)
