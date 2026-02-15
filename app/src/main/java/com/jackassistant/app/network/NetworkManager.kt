package com.jackassistant.app.network

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import androidx.fragment.app.FragmentActivity
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jackassistant.app.audio.AudioPlaybackManager
import com.jackassistant.app.network.api.ClaudeApiService
import com.jackassistant.app.network.api.OpenAiApiService
import com.jackassistant.app.security.KeystoreManager
import com.jackassistant.app.security.KeystoreResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class NetworkManager(
    private val context: Context,
    private val keystoreManager: KeystoreManager,
    private val okHttpClient: OkHttpClient = defaultOkHttpClient(context),
) {
    companion object {
        private const val CONNECT_TIMEOUT = 30L
        private const val READ_TIMEOUT = 60L
        private const val WRITE_TIMEOUT = 60L
        private const val MAX_RETRIES = 3
        private const val RETRY_DELAY_MS = 1000L


        private fun defaultOkHttpClient(context: Context): OkHttpClient {
            val loggingInterceptor = HttpLoggingInterceptor().apply {
                level = if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                    HttpLoggingInterceptor.Level.BASIC
                } else {
                    HttpLoggingInterceptor.Level.NONE
                }
                redactHeader("Authorization")
                redactHeader("x-api-key")
            }

            return OkHttpClient.Builder()
                .connectTimeout(CONNECT_TIMEOUT, TimeUnit.SECONDS)
                .readTimeout(READ_TIMEOUT, TimeUnit.SECONDS)
                .writeTimeout(WRITE_TIMEOUT, TimeUnit.SECONDS)
                .addInterceptor(loggingInterceptor)
                .build()
        }
    }

    // Claude Service (Anthropic)
    private val claudeService: ClaudeApiService by lazy {
        Retrofit.Builder()
            .baseUrl("https://api.anthropic.com/")
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ClaudeApiService::class.java)
    }

    // OpenAI Services
    private val openAiService: OpenAiApiService by lazy {
        Retrofit.Builder()
            .baseUrl("https://api.openai.com/")
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(OpenAiApiService::class.java)
    }

    private val _streamingTokenEvents = MutableSharedFlow<StreamingTokenEvent>(
        replay = 0,
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val streamingMessageIdGen = AtomicLong(1L)

    /**
     * LLM streaming events intended for live token rendering in Compose.
     *
     * UI can collect this to render incremental output without waiting for the full response.
     */
    val streamingTokenEvents: Flow<StreamingTokenEvent> = _streamingTokenEvents.asSharedFlow()

    private val gson: Gson = Gson()

    /**
     * Send a message to Claude with conversation context
     */
    suspend fun sendClaudeMessage(
        message: String,
        conversationContext: List<ConversationTurn> = emptyList(),
        activity: FragmentActivity? = null
    ): NetworkResult<String> {
        // Get API key from secure storage
        val apiKeyResult = keystoreManager.getApiKey(
            service = "anthropic",
            activity = activity,
            promptTitle = "Authenticate for Claude",
            promptSubtitle = "Access your Claude API key to send message"
        )

        val apiKey = when (apiKeyResult) {
            is KeystoreResult.Success -> apiKeyResult.data
            is KeystoreResult.Error -> return NetworkResult.Error(apiKeyResult.message)
        }

        return try {
            safeApiCall {
                val trimmedContext = conversationContext.takeLast(10)

                val messages = buildList {
                    // Add conversation context (last 10 turns)
                    trimmedContext.forEach { turn ->
                        add(ClaudeMessage(role = turn.role, content = turn.content))
                    }
                    // Add current user message
                    add(ClaudeMessage(role = "user", content = message))
                }

                val request = ClaudeRequest(
                    model = "claude-sonnet-4-20250514",
                    messages = messages,
                    max_tokens = 1000,
                    system = "You are Jack, a voice assistant. Answer clearly and concisely. Keep responses short — they will be read aloud. If you don't know something, say so. No filler phrases."
                )

                claudeService.sendMessage(
                    apiKey = apiKey,
                    request = request
                )
            }.let { response ->
                if (response.isSuccessful) {
                    val claudeResponse = response.body()
                    val content = claudeResponse?.content?.firstOrNull()?.text
                        ?: return NetworkResult.Error("Empty response from Claude")
                    NetworkResult.Success(content)
                } else {
                    val errorBody = response.errorBody()?.string()?.take(500)
                    val msg = when (response.code()) {
                        401, 403 -> "Authentication failed. Please check your API keys."
                        429 -> "Rate limited. Please try again shortly."
                        else -> "API error ${response.code()}: ${errorBody ?: response.message()}"
                    }
                    NetworkResult.Error(msg)
                }
            }
        } catch (e: IOException) {
            NetworkResult.NetworkError("Network error: ${e.message}")
        } catch (e: Exception) {
            NetworkResult.Error("Request failed: ${e.message}")
        }
    }

    /**
     * Streaming variant of [sendClaudeMessage].
     *
     * Emits [StreamingTokenEvent] updates via [streamingTokenEvents] as deltas arrive.
     */
    suspend fun sendClaudeMessageStreaming(
        message: String,
        conversationContext: List<ConversationTurn> = emptyList(),
        activity: FragmentActivity? = null,
    ): NetworkResult<String> {
        // Get API key from secure storage
        val apiKeyResult = keystoreManager.getApiKey(
            service = "anthropic",
            activity = activity,
            promptTitle = "Authenticate for Claude",
            promptSubtitle = "Access your Claude API key to send message",
        )

        val apiKey = when (apiKeyResult) {
            is KeystoreResult.Success -> apiKeyResult.data
            is KeystoreResult.Error -> return NetworkResult.Error(apiKeyResult.message)
        }

        return try {
            withContext(Dispatchers.IO) {
                val trimmedContext = conversationContext.takeLast(10)

                val messages = buildList {
                    trimmedContext.forEach { turn ->
                        add(ClaudeMessage(role = turn.role, content = turn.content))
                    }
                    add(ClaudeMessage(role = "user", content = message))
                }

                val requestObj = ClaudeStreamingRequest(
                    model = "claude-sonnet-4-20250514",
                    messages = messages,
                    max_tokens = 1000,
                    system = "You are Jack, a voice assistant. Answer clearly and concisely. Keep responses short — they will be read aloud. If you don't know something, say so. No filler phrases.",
                    stream = true,
                )

                val body = gson.toJson(requestObj)
                    .toRequestBody("application/json".toMediaType())

                val req = Request.Builder()
                    .url("https://api.anthropic.com/v1/messages")
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", "2023-06-01")
                    .header("content-type", "application/json")
                    .header("accept", "text/event-stream")
                    .post(body)
                    .build()

                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val errorBody = resp.body?.string()?.take(500)
                        val msg = when (resp.code) {
                            401, 403 -> "Authentication failed. Please check your API keys."
                            429 -> "Rate limited. Please try again shortly."
                            else -> "API error ${resp.code}: ${errorBody ?: resp.message}"
                        }
                        return@withContext NetworkResult.Error<String>(msg)
                    }

                    val source = resp.body?.source()
                        ?: return@withContext NetworkResult.Error<String>("Empty streaming response")

                    val messageId = streamingMessageIdGen.getAndIncrement()

                    val sb = StringBuilder()
                    var seq = 0
                    var eventName: String? = null
                    val dataBuf = StringBuilder()

                    fun emitDelta(text: String) {
                        if (text.isEmpty()) return
                        sb.append(text)
                        _streamingTokenEvents.tryEmit(
                            StreamingTokenEvent(
                                messageId = messageId,
                                token = text,
                                chunk = sb.toString(),
                                timestamp = SystemClock.elapsedRealtimeNanos(),
                                sequenceId = seq++,
                                isComplete = false,
                            ),
                        )
                    }

                    fun emitComplete() {
                        _streamingTokenEvents.tryEmit(
                            StreamingTokenEvent(
                                messageId = messageId,
                                token = "",
                                chunk = sb.toString(),
                                timestamp = SystemClock.elapsedRealtimeNanos(),
                                sequenceId = seq++,
                                isComplete = true,
                            ),
                        )
                    }

                    fun processEvent(ev: String?, data: String): Boolean {
                        // Return true to stop.
                        if (data == "[DONE]") return true

                        val json = try {
                            JsonParser.parseString(data).asJsonObject
                        } catch (_: Throwable) {
                            null
                        }

                        // Anthropic deltas are typically event=content_block_delta with { delta: { text: "..." } }
                        val deltaText = try {
                            json?.getAsJsonObject("delta")
                                ?.get("text")
                                ?.asString
                        } catch (_: Throwable) {
                            null
                        }

                        if (!deltaText.isNullOrEmpty()) {
                            emitDelta(deltaText)
                        }

                        if (ev == "message_stop") {
                            emitComplete()
                            return true
                        }

                        return false
                    }

                    var sawStop = false

                    while (!source.exhausted()) {
                        val line = source.readUtf8Line() ?: break

                        if (line.isBlank()) {
                            if (dataBuf.isNotEmpty()) {
                                val shouldStop = processEvent(eventName, dataBuf.toString())
                                if (shouldStop) {
                                    sawStop = true
                                    break
                                }
                            }
                            eventName = null
                            dataBuf.setLength(0)
                            continue
                        }

                        when {
                            line.startsWith("event:") -> {
                                eventName = line.removePrefix("event:").trim()
                            }

                            line.startsWith("data:") -> {
                                val part = line.removePrefix("data:").trimStart()
                                if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                                dataBuf.append(part)
                            }
                        }
                    }

                    if (!sawStop) {
                        emitComplete()
                    }

                    val out = sb.toString()
                    return@withContext if (out.isNotBlank()) {
                        NetworkResult.Success(out)
                    } else {
                        NetworkResult.Error("Empty response from Claude")
                    }
                }
            }
        } catch (e: IOException) {
            NetworkResult.NetworkError("Network error: ${e.message}")
        } catch (e: Exception) {
            NetworkResult.Error("Request failed: ${e.message}")
        }
    }

    /**
     * Transcribe audio using OpenAI Whisper
     */
    suspend fun transcribeAudio(
        audioData: ByteArray,
        activity: FragmentActivity? = null
    ): NetworkResult<String> {
        val apiKeyResult = keystoreManager.getApiKey(
            service = "openai",
            activity = activity,
            promptTitle = "Authenticate for Whisper",
            promptSubtitle = "Access your OpenAI API key for speech transcription"
        )

        val apiKey = when (apiKeyResult) {
            is KeystoreResult.Success -> apiKeyResult.data
            is KeystoreResult.Error -> return NetworkResult.Error(apiKeyResult.message)
        }

        val filePart = okhttp3.MultipartBody.Part.createFormData(
            "file",
            "audio.wav",
            okhttp3.RequestBody.create(
                "audio/wav".toMediaTypeOrNull(),
                audioData
            )
        )
        val modelPart = okhttp3.RequestBody.create(
            "text/plain".toMediaTypeOrNull(),
            "gpt-4o-mini-transcribe"
        )

        return try {
            safeApiCall {
                openAiService.transcribeAudio(
                    authorization = "Bearer $apiKey",
                    file = filePart,
                    model = modelPart
                )
            }.let { response ->
                if (response.isSuccessful) {
                    val transcription = response.body()?.text
                        ?: return NetworkResult.Error("Empty transcription response")
                    NetworkResult.Success(transcription)
                } else {
                    val errorBody = response.errorBody()?.string()?.take(500)
                    val msg = when (response.code()) {
                        401, 403 -> "Authentication failed. Please check your API keys."
                        429 -> "Rate limited. Please try again shortly."
                        else -> "API error ${response.code()}: ${errorBody ?: response.message()}"
                    }
                    NetworkResult.Error(msg)
                }
            }
        } catch (e: IOException) {
            NetworkResult.NetworkError("Network error: ${e.message}")
        } catch (e: Exception) {
            NetworkResult.Error("Request failed: ${e.message}")
        }
    }

    /**
     * Generate speech using OpenAI TTS
     */
    suspend fun generateSpeech(
        text: String,
        voice: String = "echo",
        activity: FragmentActivity? = null
    ): NetworkResult<ByteArray> {
        val apiKeyResult = keystoreManager.getApiKey(
            service = "openai",
            activity = activity,
            promptTitle = "Authenticate for TTS",
            promptSubtitle = "Access your OpenAI API key for text-to-speech"
        )

        val apiKey = when (apiKeyResult) {
            is KeystoreResult.Success -> apiKeyResult.data
            is KeystoreResult.Error -> return NetworkResult.Error(apiKeyResult.message)
        }

        val request = TtsRequest(
            model = "gpt-4o-mini-tts",
            input = text,
            voice = voice,
            response_format = "mp3"
        )

        return try {
            safeApiCall {
                openAiService.generateSpeech(
                    authorization = "Bearer $apiKey",
                    request = request
                )
            }.let { response ->
                if (response.isSuccessful) {
                    val audioData = response.body()?.bytes()
                        ?: return NetworkResult.Error("Empty TTS response")
                    NetworkResult.Success(audioData)
                } else {
                    val errorBody = response.errorBody()?.string()?.take(500)
                    val msg = when (response.code()) {
                        401, 403 -> "Authentication failed. Please check your API keys."
                        429 -> "Rate limited. Please try again shortly."
                        else -> "API error ${response.code()}: ${errorBody ?: response.message()}"
                    }
                    NetworkResult.Error(msg)
                }
            }
        } catch (e: IOException) {
            NetworkResult.NetworkError("Network error: ${e.message}")
        } catch (e: Exception) {
            NetworkResult.Error("Request failed: ${e.message}")
        }
    }

    /**
     * Convenience wrapper: generate MP3 speech and immediately play it through [AudioPlaybackManager].
     */
    suspend fun generateSpeechAndPlay(
        text: String,
        playbackManager: AudioPlaybackManager,
        voice: String = "echo",
        activity: FragmentActivity? = null,
    ): NetworkResult<java.io.File> {
        return when (val tts = generateSpeech(text = text, voice = voice, activity = activity)) {
            is NetworkResult.Error -> NetworkResult.Error(tts.message)
            is NetworkResult.NetworkError -> NetworkResult.NetworkError(tts.message)
            is NetworkResult.Success -> {
                when (val playResult = playbackManager.playMp3Bytes(tts.data)) {
                    is AudioPlaybackManager.NetworklessPlayResult.Success -> NetworkResult.Success(playResult.file)
                    is AudioPlaybackManager.NetworklessPlayResult.Error -> NetworkResult.Error(
                        "Generated speech but playback failed: ${playResult.throwable.message}"
                    )
                }
            }
        }
    }

    private suspend fun <T> safeApiCall(
        maxRetries: Int = MAX_RETRIES,
        call: suspend () -> Response<T>
    ): Response<T> {
        var lastException: Exception? = null
        
        repeat(maxRetries) { attempt ->
            try {
                return call()
            } catch (e: SocketTimeoutException) {
                lastException = e
                if (attempt == maxRetries - 1) {
                    throw IOException("Request timeout after $maxRetries attempts. Please check your internet connection.")
                }
            } catch (e: IOException) {
                lastException = e
                if (attempt == maxRetries - 1) {
                    throw IOException("Network error: ${e.message}")
                }
            } catch (e: Exception) {
                lastException = e
                if (attempt == maxRetries - 1) {
                    throw e
                }
            }
            
            // Wait before retrying (except on last attempt)
            if (attempt < maxRetries - 1) {
                delay(RETRY_DELAY_MS * (attempt + 1)) // Exponential backoff
            }
        }
        
        throw Exception("Failed after $maxRetries attempts: ${lastException?.message}")
    }
}

// Data classes for API requests and responses
data class ConversationTurn(
    val role: String, // "user" or "assistant"
    val content: String
)

data class ClaudeMessage(
    val role: String,
    val content: String
)

data class ClaudeRequest(
    val model: String,
    val messages: List<ClaudeMessage>,
    val max_tokens: Int,
    val system: String? = null
)

data class ClaudeStreamingRequest(
    val model: String,
    val messages: List<ClaudeMessage>,
    val max_tokens: Int,
    val system: String? = null,
    val stream: Boolean = true,
)

data class ClaudeResponse(
    val content: List<ClaudeContent>
)

data class ClaudeContent(
    val text: String
)

data class TranscriptionResponse(
    val text: String
)

data class TtsRequest(
    val model: String,
    val input: String,
    val voice: String,
    val response_format: String
)

// Result sealed class
sealed class NetworkResult<T> {
    data class Success<T>(val data: T) : NetworkResult<T>()
    data class Error<T>(val message: String) : NetworkResult<T>()
    data class NetworkError<T>(val message: String) : NetworkResult<T>()
}