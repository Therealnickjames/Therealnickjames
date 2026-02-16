package com.jackassistant.app.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class OfflineTtsSpeaker(
    appContext: Context,
) {
    private val appContext = appContext.applicationContext

    @Volatile
    private var tts: TextToSpeech? = null

    suspend fun speak(text: String): Boolean {
        val clean = text.trim()
        if (clean.isBlank()) return false

        val engine = ensureEngine() ?: return false
        val utteranceId = "jack-offline-${UUID.randomUUID()}"
        val done = CompletableDeferred<Boolean>()

        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit

                override fun onDone(utteranceId: String?) {
                    done.complete(true)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    done.complete(false)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    done.complete(false)
                }
            },
        )

        val queued = engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (queued != TextToSpeech.SUCCESS) return false

        return done.await()
    }

    fun shutdown() {
        val instance = tts
        tts = null
        try {
            instance?.stop()
        } catch (_: Throwable) {
        }
        try {
            instance?.shutdown()
        } catch (_: Throwable) {
        }
    }

    private suspend fun ensureEngine(): TextToSpeech? {
        val existing = tts
        if (existing != null) return existing

        val created = suspendCancellableCoroutine<TextToSpeech?> { cont ->
            var local: TextToSpeech? = null
            local = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    try {
                        local?.language = Locale.getDefault()
                    } catch (_: Throwable) {
                    }
                    cont.resume(local)
                } else {
                    try {
                        local?.shutdown()
                    } catch (_: Throwable) {
                    }
                    cont.resume(null)
                }
            }
        }

        tts = created
        return created
    }
}
