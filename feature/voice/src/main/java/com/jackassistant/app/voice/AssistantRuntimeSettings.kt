package com.jackassistant.app.voice

import android.content.Context
import android.content.SharedPreferences

object AssistantRuntimeSettings {
    const val PREFS_NAME = "jack_user_settings"

    const val KEY_TTS_VOICE = "assistant_tts_voice"
    const val KEY_PERSONALITY = "assistant_personality"
    const val KEY_PROACTIVE_CONTEXT_ENABLED = "assistant_proactive_context_enabled"
    const val KEY_OFFLINE_FAST_TTS_FALLBACK_ENABLED = "assistant_offline_fast_tts_fallback_enabled"
    const val KEY_OFFLINE_STT_FALLBACK_ENABLED = "assistant_offline_stt_fallback_enabled"
    const val KEY_BARGE_IN_EARCON_ENABLED = "assistant_barge_in_earcon_enabled"
    const val KEY_NOTIFICATION_READOUT_ENABLED = "assistant_notification_readout_enabled"

    const val VOICE_ALLOY = "alloy"
    const val VOICE_ECHO = "echo"
    const val VOICE_FABLE = "fable"
    const val VOICE_ONYX = "onyx"
    const val VOICE_NOVA = "nova"
    const val VOICE_SHIMMER = "shimmer"

    const val PERSONALITY_FORMAL = "formal"
    const val PERSONALITY_CASUAL = "casual"
    const val PERSONALITY_PIRATE = "pirate"

    val SUPPORTED_VOICES = listOf(VOICE_ALLOY, VOICE_ECHO, VOICE_FABLE, VOICE_ONYX, VOICE_NOVA, VOICE_SHIMMER)
    val SUPPORTED_PERSONALITIES = listOf(PERSONALITY_FORMAL, PERSONALITY_CASUAL, PERSONALITY_PIRATE)

    data class Config(
        val ttsVoice: String,
        val personality: String,
        val proactiveContextEnabled: Boolean,
        val offlineFastTtsFallbackEnabled: Boolean,
        val offlineSttFallbackEnabled: Boolean,
        val bargeInEarconEnabled: Boolean,
        val notificationReadoutEnabled: Boolean,
    )

    val DEFAULT = Config(
        ttsVoice = VOICE_ECHO,
        personality = PERSONALITY_CASUAL,
        proactiveContextEnabled = true,
        offlineFastTtsFallbackEnabled = true,
        offlineSttFallbackEnabled = true,
        bargeInEarconEnabled = true,
        notificationReadoutEnabled = false,
    )

    fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun load(prefs: SharedPreferences): Config {
        val voice = prefs.getString(KEY_TTS_VOICE, DEFAULT.ttsVoice).orEmpty().lowercase()
        val personality = prefs.getString(KEY_PERSONALITY, DEFAULT.personality).orEmpty().lowercase()

        return Config(
            ttsVoice = if (voice in SUPPORTED_VOICES) voice else DEFAULT.ttsVoice,
            personality = if (personality in SUPPORTED_PERSONALITIES) personality else DEFAULT.personality,
            proactiveContextEnabled = prefs.getBoolean(
                KEY_PROACTIVE_CONTEXT_ENABLED,
                DEFAULT.proactiveContextEnabled,
            ),
            offlineFastTtsFallbackEnabled = prefs.getBoolean(
                KEY_OFFLINE_FAST_TTS_FALLBACK_ENABLED,
                DEFAULT.offlineFastTtsFallbackEnabled,
            ),
            offlineSttFallbackEnabled = prefs.getBoolean(
                KEY_OFFLINE_STT_FALLBACK_ENABLED,
                DEFAULT.offlineSttFallbackEnabled,
            ),
            bargeInEarconEnabled = prefs.getBoolean(
                KEY_BARGE_IN_EARCON_ENABLED,
                DEFAULT.bargeInEarconEnabled,
            ),
            notificationReadoutEnabled = prefs.getBoolean(
                KEY_NOTIFICATION_READOUT_ENABLED,
                DEFAULT.notificationReadoutEnabled,
            ),
        )
    }
}
