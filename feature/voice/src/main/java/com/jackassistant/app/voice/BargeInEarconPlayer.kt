package com.jackassistant.app.voice

import android.media.AudioManager
import android.media.ToneGenerator

class BargeInEarconPlayer(
    private val toneDurationMs: Int = 80,
) {

    fun play() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, toneDurationMs)
            tg.release()
        } catch (_: Throwable) {
        }
    }
}
