package com.jackassistant.app.wakeword

import android.content.Context
import android.content.SharedPreferences

object WakeWordCalibration {
    const val PREFS_NAME = "jack_user_settings"

    const val KEY_PROFILE = "wake_word_calibration_profile"
    const val KEY_THRESHOLD = "wake_word_detection_threshold"
    const val KEY_SMOOTHING_FRAMES = "wake_word_smoothing_frames"
    const val KEY_REFRACTORY_MS = "wake_word_refractory_ms"

    enum class ProfileId {
        R1,
        R2,
        R3,
        CUSTOM,
    }

    data class Config(
        val profile: ProfileId,
        val threshold: Float,
        val smoothingFrames: Int,
        val refractoryMs: Long,
    )

    private val R1 = Config(
        profile = ProfileId.R1,
        threshold = 0.50f,
        smoothingFrames = 8,
        refractoryMs = 1_500L,
    )

    private val R2 = Config(
        profile = ProfileId.R2,
        threshold = 0.55f,
        smoothingFrames = 8,
        refractoryMs = 1_500L,
    )

    private val R3 = Config(
        profile = ProfileId.R3,
        threshold = 0.60f,
        smoothingFrames = 8,
        refractoryMs = 1_500L,
    )

    val DEFAULT: Config = R2

    fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun preset(profileId: ProfileId): Config {
        return when (profileId) {
            ProfileId.R1 -> R1
            ProfileId.R2 -> R2
            ProfileId.R3 -> R3
            ProfileId.CUSTOM -> DEFAULT.copy(profile = ProfileId.CUSTOM)
        }
    }

    fun selectedProfile(prefs: SharedPreferences): ProfileId {
        val raw = prefs.getString(KEY_PROFILE, DEFAULT.profile.name).orEmpty()
        return try {
            ProfileId.valueOf(raw)
        } catch (_: Throwable) {
            DEFAULT.profile
        }
    }

    fun load(prefs: SharedPreferences): Config {
        val selected = selectedProfile(prefs)
        val base = when (selected) {
            ProfileId.R1 -> R1
            ProfileId.R2 -> R2
            ProfileId.R3 -> R3
            ProfileId.CUSTOM -> DEFAULT
        }

        val threshold = prefs.getFloat(KEY_THRESHOLD, base.threshold).coerceIn(0.1f, 1.0f)
        val smoothingFrames = prefs.getInt(KEY_SMOOTHING_FRAMES, base.smoothingFrames).coerceIn(1, 32)
        val refractoryMs = prefs.getLong(KEY_REFRACTORY_MS, base.refractoryMs).coerceIn(400L, 4_000L)

        return Config(
            profile = selected,
            threshold = threshold,
            smoothingFrames = smoothingFrames,
            refractoryMs = refractoryMs,
        )
    }

    fun savePreset(
        prefs: SharedPreferences,
        profileId: ProfileId,
    ) {
        val preset = preset(profileId)
        prefs.edit()
            .putString(KEY_PROFILE, profileId.name)
            .putFloat(KEY_THRESHOLD, preset.threshold)
            .putInt(KEY_SMOOTHING_FRAMES, preset.smoothingFrames)
            .putLong(KEY_REFRACTORY_MS, preset.refractoryMs)
            .apply()
    }

    fun saveCustom(
        prefs: SharedPreferences,
        threshold: Float,
        smoothingFrames: Int,
        refractoryMs: Long,
    ) {
        prefs.edit()
            .putString(KEY_PROFILE, ProfileId.CUSTOM.name)
            .putFloat(KEY_THRESHOLD, threshold.coerceIn(0.1f, 1.0f))
            .putInt(KEY_SMOOTHING_FRAMES, smoothingFrames.coerceIn(1, 32))
            .putLong(KEY_REFRACTORY_MS, refractoryMs.coerceIn(400L, 4_000L))
            .apply()
    }
}
