package com.jackassistant.app.audio

/**
 * Emitted at (roughly) 10–20ms cadence while recording.
 *
 * [timestamp] is [android.os.SystemClock.elapsedRealtimeNanos] for monotonic timing.
 */
data class AudioLevelEvent(
    val levelDbfs: Float,
    val vadActive: Boolean,
    val elapsedMs: Long,
    val silenceMs: Long,
    val timestamp: Long, // elapsedRealtimeNanos
)
