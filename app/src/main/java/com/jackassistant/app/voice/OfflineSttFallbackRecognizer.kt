package com.jackassistant.app.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class OfflineSttFallbackRecognizer(
    appContext: Context,
) {
    private val appContext = appContext.applicationContext

    suspend fun listenOnce(timeoutMs: Long = 10_000L): String? {
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            return null
        }

        return suspendCancellableCoroutine { cont ->
            val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
            val timeoutHandler = Handler(Looper.getMainLooper())

            val finish: (String?) -> Unit = { text ->
                timeoutHandler.removeCallbacksAndMessages(null)
                try {
                    recognizer.stopListening()
                } catch (_: Throwable) {
                }
                try {
                    recognizer.destroy()
                } catch (_: Throwable) {
                }
                if (cont.isActive) {
                    cont.resume(text)
                }
            }

            recognizer.setRecognitionListener(
                object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit

                    override fun onError(error: Int) {
                        finish(null)
                    }

                    override fun onResults(results: Bundle?) {
                        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        finish(list.firstOrNull()?.trim()?.takeIf { it.isNotBlank() })
                    }

                    override fun onPartialResults(partialResults: Bundle?) = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                },
            )

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }

            timeoutHandler.postDelayed({ finish(null) }, timeoutMs)
            recognizer.startListening(intent)

            cont.invokeOnCancellation {
                timeoutHandler.removeCallbacksAndMessages(null)
                try {
                    recognizer.cancel()
                } catch (_: Throwable) {
                }
                try {
                    recognizer.destroy()
                } catch (_: Throwable) {
                }
            }
        }
    }
}
