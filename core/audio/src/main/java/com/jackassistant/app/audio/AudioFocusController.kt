package com.jackassistant.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Audio focus helper for microphone capture.
 */
class AudioFocusController(
    context: Context,
    private val tag: String = "AudioFocusController",
    private val onFocusLost: (transient: Boolean) -> Unit,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private var focusRequest: AudioFocusRequest? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                Log.d(tag, "AUDIOFOCUS_LOSS")
                onFocusLost(false)
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                Log.d(tag, "AUDIOFOCUS_LOSS_TRANSIENT")
                onFocusLost(true)
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                Log.d(tag, "AUDIOFOCUS_GAIN")
                // We don't auto-resume; manager decides.
            }

            else -> {
                Log.d(tag, "AUDIOFOCUS_CHANGE=$change")
            }
        }
    }

    fun requestFocus(): Boolean {
        val result = if (Build.VERSION.SDK_INT >= 26) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(focusListener)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(true)
                .build()
            val r = audioManager.requestAudioFocus(req)
            if (r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                focusRequest = req
            }
            r
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusListener,
                AudioManager.STREAM_VOICE_CALL,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            )
        }

        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        Log.d(tag, "requestFocus granted=$granted")
        return granted
    }

    fun abandonFocus() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                focusRequest = null
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(focusListener)
            }
        } catch (e: Exception) {
            Log.w(tag, "abandonFocus failed", e)
        }
    }
}
