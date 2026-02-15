package com.jackassistant.app.network

import android.net.Uri
import androidx.fragment.app.FragmentActivity
import com.google.gson.Gson
import com.jackassistant.app.audio.pipe.PipeRegistry
import com.jackassistant.app.network.api.OpenAiApiService
import com.jackassistant.app.security.KeystoreManager
import com.jackassistant.app.security.KeystoreResult
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.buffer
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/**
 * OpenAI TTS client.
 *
 * Dispatch requirement: model=gpt-4o-mini-tts, voice=echo, response_format=opus.
 */
class TtsStreamingClient(
    private val keystoreManager: KeystoreManager,
    private val httpClient: OkHttpClient,
) {

    data class TtsStream(
        val mediaItemUri: Uri,
        val mimeType: String,
        val job: Job,
    )

    private val gson = Gson()

    private val openAiService: OpenAiApiService = Retrofit.Builder()
        .baseUrl("https://api.openai.com/")
        .client(httpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(OpenAiApiService::class.java)

    /**
     * Legacy (non-streaming) API used by older code paths.
     *
     * Prefer [startSynthesizeOpusStream] for true progressive playback.
     */
    suspend fun synthesizeOpus(
        text: String,
        activity: FragmentActivity? = null,
        model: String = "gpt-4o-mini-tts",
        voice: String = "echo",
    ): ByteArray {
        val apiKey = when (val res = keystoreManager.getApiKey(
            service = "openai",
            activity = activity,
            promptTitle = "Authenticate for OpenAI",
            promptSubtitle = "Access your OpenAI API key",
        )) {
            is KeystoreResult.Success -> res.data
            is KeystoreResult.Error -> throw IllegalStateException(res.message)
        }

        return synthesizeOpus(
            text = text,
            openAiApiKey = apiKey,
            model = model,
            voice = voice,
        )
    }

    suspend fun synthesizeOpus(
        text: String,
        openAiApiKey: String,
        model: String = "gpt-4o-mini-tts",
        voice: String = "echo",
    ): ByteArray = withContext(Dispatchers.IO) {
        if (text.isBlank()) throw IllegalArgumentException("TTS input text is blank")

        val req = TtsRequest(
            model = model,
            input = text,
            voice = voice,
            response_format = "opus",
        )

        val resp = openAiService.generateSpeech(
            authorization = "Bearer $openAiApiKey",
            request = req,
        )

        if (!resp.isSuccessful) {
            val err = resp.errorBody()?.string()?.take(500)
            throw IOException("OpenAI TTS error ${resp.code()}: ${err ?: resp.message()}")
        }

        resp.body()?.bytes() ?: throw IOException("Empty TTS response body")
    }

    /**
     * Starts an in-memory streaming TTS synthesis and returns a MediaItem URI immediately.
     *
     * The returned URI is of the form: pipe://tts/<id>
     */
    fun startSynthesizeOpusStream(
        text: String,
        openAiApiKey: String,
        scope: CoroutineScope,
        model: String = "gpt-4o-mini-tts",
        voice: String = "echo",
        onFirstAudioByte: (() -> Unit)? = null,
        maxRetries: Int = 2,
        retryDelayMs: Long = 1_000L,
    ): TtsStream {
        require(text.isNotBlank()) { "TTS input text is blank" }

        val handle = PipeRegistry.create()
        val uri = Uri.parse("pipe://tts/${handle.id}")

        val job = scope.launch(Dispatchers.IO) {
            val sink = handle.pipe.sink.buffer()
            var attempt = 0
            var wroteAny = false

            try {
                while (true) {
                    attempt++

                    val bodyJson = gson.toJson(
                        mapOf(
                            "model" to model,
                            "input" to text,
                            "voice" to voice,
                            "response_format" to "opus",
                        )
                    )

                    val req = Request.Builder()
                        .url("https://api.openai.com/v1/audio/speech")
                        .header("Authorization", "Bearer $openAiApiKey")
                        .header("Content-Type", "application/json")
                        .post(bodyJson.toRequestBody("application/json".toMediaType()))
                        .build()

                    try {
                        var retryThisAttempt = false

                        httpClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                val code = resp.code
                                val retryable = (code == 429 || code == 503)
                                val err = resp.body?.string()?.take(500)

                                if (!wroteAny && retryable && attempt <= (1 + maxRetries)) {
                                    retryThisAttempt = true
                                    return@use
                                }

                                throw IOException("OpenAI TTS error $code: ${err ?: resp.message}")
                            }

                            val source = resp.body?.source() ?: throw IOException("Empty TTS response body")
                            val buf = Buffer()

                            while (true) {
                                val n = source.read(buf, 4L * 1024L)
                                if (n == -1L) break
                                if (n == 0L) continue
                                if (!wroteAny) {
                                    try {
                                        onFirstAudioByte?.invoke()
                                    } catch (_: Throwable) {
                                    }
                                }
                                wroteAny = true
                                sink.write(buf, n)
                                sink.flush() // low latency
                            }
                        }

                        if (retryThisAttempt) {
                            delay(retryDelayMs)
                            continue
                        }

                        break
                    } catch (t: Throwable) {
                        val shouldRetry = !wroteAny && t is IOException && attempt <= (1 + maxRetries)
                        if (shouldRetry) {
                            delay(retryDelayMs)
                            continue
                        }
                        throw t
                    }
                }
            } finally {
                try {
                    sink.close()
                } catch (_: Throwable) {
                }
            }
        }

        return TtsStream(
            mediaItemUri = uri,
            mimeType = "audio/ogg",
            job = job,
        )
    }
}
