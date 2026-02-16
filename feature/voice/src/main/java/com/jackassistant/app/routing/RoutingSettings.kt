package com.jackassistant.app.routing

import android.content.Context
import android.content.SharedPreferences

object RoutingSettings {
    const val PREFS_NAME = "jack_user_settings"

    const val KEY_FAST_PATH_MIN_CONFIDENCE = "routing_fast_path_min_confidence"
    const val KEY_FAST_TIME_ENABLED = "routing_fast_time_enabled"
    const val KEY_FAST_DATE_ENABLED = "routing_fast_date_enabled"
    const val KEY_FAST_MATH_ENABLED = "routing_fast_math_enabled"
    const val KEY_FAST_WEATHER_ENABLED = "routing_fast_weather_enabled"
    const val KEY_FAST_NOTE_READBACK_ENABLED = "routing_fast_note_readback_enabled"

    const val KEY_FAST_TIME_CONFIDENCE = "routing_fast_time_confidence"
    const val KEY_FAST_DATE_CONFIDENCE = "routing_fast_date_confidence"
    const val KEY_FAST_MATH_CONFIDENCE = "routing_fast_math_confidence"
    const val KEY_FAST_WEATHER_CONFIDENCE = "routing_fast_weather_confidence"
    const val KEY_FAST_NOTE_READBACK_CONFIDENCE = "routing_fast_note_readback_confidence"

    const val KEY_COMPLEX_PARTIAL_CONFIDENCE = "routing_complex_partial_confidence"
    const val KEY_COMPLEX_FINAL_CONFIDENCE = "routing_complex_final_confidence"
    const val KEY_DEFAULT_PARTIAL_CONFIDENCE = "routing_default_partial_confidence"
    const val KEY_DEFAULT_FINAL_CONFIDENCE = "routing_default_final_confidence"

    const val KEY_PREWARM_ON_UNDECIDED_PARTIAL = "routing_prewarm_on_undecided_partial"
    const val KEY_PREWARM_ON_COMPLEX = "routing_prewarm_on_complex"

    const val KEY_ADAPTIVE_ENDPOINTING_ENABLED = "routing_adaptive_endpointing_enabled"
    const val KEY_ENDPOINTING_HIGH_CONFIDENCE_MIN = "routing_endpointing_high_confidence_min"
    const val KEY_ENDPOINTING_FAST_SILENCE_MS = "routing_endpointing_fast_silence_ms"
    const val KEY_ENDPOINTING_HIGH_CONFIDENCE_SILENCE_MS = "routing_endpointing_high_confidence_silence_ms"
    const val KEY_ENDPOINTING_DEFAULT_SILENCE_MS = "routing_endpointing_default_silence_ms"

    const val KEY_FAST_SPECULATIVE_ENABLED = "routing_fast_speculative_enabled"
    const val KEY_FAST_SPECULATIVE_MIN_CONFIDENCE = "routing_fast_speculative_min_confidence"
    const val KEY_FAST_SPECULATIVE_MIN_PARTIAL_CHARS = "routing_fast_speculative_min_partial_chars"

    data class Config(
        val fastPathMinConfidence: Float,
        val fastTimeEnabled: Boolean,
        val fastDateEnabled: Boolean,
        val fastMathEnabled: Boolean,
        val fastWeatherEnabled: Boolean,
        val fastNoteReadbackEnabled: Boolean,
        val fastTimeConfidence: Float,
        val fastDateConfidence: Float,
        val fastMathConfidence: Float,
        val fastWeatherConfidence: Float,
        val fastNoteReadbackConfidence: Float,
        val complexPartialConfidence: Float,
        val complexFinalConfidence: Float,
        val defaultPartialConfidence: Float,
        val defaultFinalConfidence: Float,
        val prewarmOnUndecidedPartial: Boolean,
        val prewarmOnComplex: Boolean,
        val adaptiveEndpointingEnabled: Boolean,
        val endpointingHighConfidenceMin: Float,
        val endpointingFastSilenceMs: Long,
        val endpointingHighConfidenceSilenceMs: Long,
        val endpointingDefaultSilenceMs: Long,
        val fastSpeculativeEnabled: Boolean,
        val fastSpeculativeMinConfidence: Float,
        val fastSpeculativeMinPartialChars: Int,
    )

    val DEFAULT = Config(
        fastPathMinConfidence = 0.8f,
        fastTimeEnabled = true,
        fastDateEnabled = true,
        fastMathEnabled = true,
        fastWeatherEnabled = true,
        fastNoteReadbackEnabled = true,
        fastTimeConfidence = 0.9f,
        fastDateConfidence = 0.85f,
        fastMathConfidence = 0.9f,
        fastWeatherConfidence = 0.8f,
        fastNoteReadbackConfidence = 0.95f,
        complexPartialConfidence = 0.75f,
        complexFinalConfidence = 0.9f,
        defaultPartialConfidence = 0.35f,
        defaultFinalConfidence = 0.55f,
        prewarmOnUndecidedPartial = true,
        prewarmOnComplex = true,
        adaptiveEndpointingEnabled = true,
        endpointingHighConfidenceMin = 0.82f,
        endpointingFastSilenceMs = 500L,
        endpointingHighConfidenceSilenceMs = 700L,
        endpointingDefaultSilenceMs = 1_000L,
        fastSpeculativeEnabled = true,
        fastSpeculativeMinConfidence = 0.90f,
        fastSpeculativeMinPartialChars = 14,
    )

    fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun load(prefs: SharedPreferences): Config {
        return Config(
            fastPathMinConfidence = prefs.getFloat(KEY_FAST_PATH_MIN_CONFIDENCE, DEFAULT.fastPathMinConfidence)
                .coerceIn(0f, 1f),
            fastTimeEnabled = prefs.getBoolean(KEY_FAST_TIME_ENABLED, DEFAULT.fastTimeEnabled),
            fastDateEnabled = prefs.getBoolean(KEY_FAST_DATE_ENABLED, DEFAULT.fastDateEnabled),
            fastMathEnabled = prefs.getBoolean(KEY_FAST_MATH_ENABLED, DEFAULT.fastMathEnabled),
            fastWeatherEnabled = prefs.getBoolean(KEY_FAST_WEATHER_ENABLED, DEFAULT.fastWeatherEnabled),
            fastNoteReadbackEnabled = prefs.getBoolean(
                KEY_FAST_NOTE_READBACK_ENABLED,
                DEFAULT.fastNoteReadbackEnabled,
            ),
            fastTimeConfidence = prefs.getFloat(KEY_FAST_TIME_CONFIDENCE, DEFAULT.fastTimeConfidence).coerceIn(0f, 1f),
            fastDateConfidence = prefs.getFloat(KEY_FAST_DATE_CONFIDENCE, DEFAULT.fastDateConfidence).coerceIn(0f, 1f),
            fastMathConfidence = prefs.getFloat(KEY_FAST_MATH_CONFIDENCE, DEFAULT.fastMathConfidence).coerceIn(0f, 1f),
            fastWeatherConfidence = prefs.getFloat(KEY_FAST_WEATHER_CONFIDENCE, DEFAULT.fastWeatherConfidence)
                .coerceIn(0f, 1f),
            fastNoteReadbackConfidence = prefs.getFloat(
                KEY_FAST_NOTE_READBACK_CONFIDENCE,
                DEFAULT.fastNoteReadbackConfidence,
            ).coerceIn(0f, 1f),
            complexPartialConfidence = prefs.getFloat(
                KEY_COMPLEX_PARTIAL_CONFIDENCE,
                DEFAULT.complexPartialConfidence,
            ).coerceIn(0f, 1f),
            complexFinalConfidence = prefs.getFloat(KEY_COMPLEX_FINAL_CONFIDENCE, DEFAULT.complexFinalConfidence)
                .coerceIn(0f, 1f),
            defaultPartialConfidence = prefs.getFloat(KEY_DEFAULT_PARTIAL_CONFIDENCE, DEFAULT.defaultPartialConfidence)
                .coerceIn(0f, 1f),
            defaultFinalConfidence = prefs.getFloat(KEY_DEFAULT_FINAL_CONFIDENCE, DEFAULT.defaultFinalConfidence)
                .coerceIn(0f, 1f),
            prewarmOnUndecidedPartial = prefs.getBoolean(
                KEY_PREWARM_ON_UNDECIDED_PARTIAL,
                DEFAULT.prewarmOnUndecidedPartial,
            ),
            prewarmOnComplex = prefs.getBoolean(KEY_PREWARM_ON_COMPLEX, DEFAULT.prewarmOnComplex),
            adaptiveEndpointingEnabled = prefs.getBoolean(
                KEY_ADAPTIVE_ENDPOINTING_ENABLED,
                DEFAULT.adaptiveEndpointingEnabled,
            ),
            endpointingHighConfidenceMin = prefs.getFloat(
                KEY_ENDPOINTING_HIGH_CONFIDENCE_MIN,
                DEFAULT.endpointingHighConfidenceMin,
            ).coerceIn(0f, 1f),
            endpointingFastSilenceMs = prefs.getLong(
                KEY_ENDPOINTING_FAST_SILENCE_MS,
                DEFAULT.endpointingFastSilenceMs,
            ).coerceIn(300L, 2000L),
            endpointingHighConfidenceSilenceMs = prefs.getLong(
                KEY_ENDPOINTING_HIGH_CONFIDENCE_SILENCE_MS,
                DEFAULT.endpointingHighConfidenceSilenceMs,
            ).coerceIn(300L, 2000L),
            endpointingDefaultSilenceMs = prefs.getLong(
                KEY_ENDPOINTING_DEFAULT_SILENCE_MS,
                DEFAULT.endpointingDefaultSilenceMs,
            ).coerceIn(300L, 2500L),
            fastSpeculativeEnabled = prefs.getBoolean(
                KEY_FAST_SPECULATIVE_ENABLED,
                DEFAULT.fastSpeculativeEnabled,
            ),
            fastSpeculativeMinConfidence = prefs.getFloat(
                KEY_FAST_SPECULATIVE_MIN_CONFIDENCE,
                DEFAULT.fastSpeculativeMinConfidence,
            ).coerceIn(0f, 1f),
            fastSpeculativeMinPartialChars = prefs.getInt(
                KEY_FAST_SPECULATIVE_MIN_PARTIAL_CHARS,
                DEFAULT.fastSpeculativeMinPartialChars,
            ).coerceIn(4, 200),
        )
    }
}
