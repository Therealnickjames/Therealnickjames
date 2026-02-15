package com.jackassistant.app.audio

object AudioConstants {
    // Whisper API requirement
    const val SAMPLE_RATE_HZ: Int = 16_000

    // VAD default behavior
    const val DEFAULT_SILENCE_DURATION_MS: Long = 1_500L

    // dBFS threshold. Typical speech (close mic) is around -30 to -10 dBFS; silence/noise lower.
    const val DEFAULT_SILENCE_THRESHOLD_DBFS: Float = -40f

    // We expose audio level updates at the same cadence we read from AudioRecord.
    const val TARGET_READ_CHUNK_MS: Int = 20 // 20ms frames are a common VAD window

    data class BargeInProfile(
        val minChars: Int,
        val minWords: Int,
        val recentAudioWindowMs: Long,
        val minRecentVadActiveFrames: Int,
        val minRecentPeakDbfs: Float,
    )

    // Anti-echo barge-in profiles.
    val BARGE_IN_PROFILE_DEFAULT = BargeInProfile(
        minChars = 8,
        minWords = 2,
        recentAudioWindowMs = 1_200L,
        minRecentVadActiveFrames = 6, // ~120ms at 20ms cadence
        minRecentPeakDbfs = -42f,
    )

    val BARGE_IN_PROFILE_SPEAKER = BargeInProfile(
        minChars = 8,
        minWords = 3,
        recentAudioWindowMs = 1_400L,
        minRecentVadActiveFrames = 9,
        minRecentPeakDbfs = -36f,
    )

    val BARGE_IN_PROFILE_HEADSET = BargeInProfile(
        minChars = 6,
        minWords = 2,
        recentAudioWindowMs = 900L,
        minRecentVadActiveFrames = 4,
        minRecentPeakDbfs = -46f,
    )

    const val BARGE_IN_RECENT_AUDIO_BUFFER_MS: Long = 2_000L

    fun bargeInProfileForRoute(type: AudioPlaybackManager.OutputRouteType): BargeInProfile {
        return when (type) {
            AudioPlaybackManager.OutputRouteType.Speaker,
            AudioPlaybackManager.OutputRouteType.Earpiece -> BARGE_IN_PROFILE_SPEAKER

            AudioPlaybackManager.OutputRouteType.Bluetooth,
            AudioPlaybackManager.OutputRouteType.Wired -> BARGE_IN_PROFILE_HEADSET

            AudioPlaybackManager.OutputRouteType.Unknown -> BARGE_IN_PROFILE_DEFAULT
        }
    }
}
