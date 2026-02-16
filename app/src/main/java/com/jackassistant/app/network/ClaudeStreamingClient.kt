package com.jackassistant.app.network

import android.os.SystemClock
import android.util.Log
import androidx.fragment.app.FragmentActivity
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jackassistant.app.security.KeystoreManager
import com.jackassistant.app.security.KeystoreResult
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOn
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Anthropic (Claude) SSE streaming client.
 *
 * - POST /v1/messages with stream=true
 * - Parses SSE events and emits incremental deltas.
 * - Also emits [StreamingTokenEvent] updates for UI token rendering.
 */
class ClaudeStreamingClient(
    private val httpClient: OkHttpClient,
    private val keystoreManager: KeystoreManager,
    private val tag: String = "ClaudeStreamingClient",
) {

    data class DeltaEvent(
        val messageId: Long,
        val delta: String,
        val fullText: String,
        val isComplete: Boolean,
    )

    private val gson = Gson()

    private val messageIdGen = AtomicLong(1L)

    private val _streamingTokenEvents = MutableSharedFlow<StreamingTokenEvent>(
        replay = 0,
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val streamingTokenEvents: Flow<StreamingTokenEvent> = _streamingTokenEvents.asSharedFlow()

    fun streamMessage(
        message: String,
        conversationContext: List<ConversationTurn> = emptyList(),
        activity: FragmentActivity? = null,
        model: String = "claude-sonnet-4-20250514",
        maxTokens: Int = 800,
    ): Flow<DeltaEvent> = channelFlow {
        val apiKey = when (val res = keystoreManager.getApiKey(
            service = "anthropic",
            activity = activity,
            promptTitle = "Authenticate for Claude",
            promptSubtitle = "Access your Claude API key",
        )) {
            is KeystoreResult.Success -> res.data
            is KeystoreResult.Error -> throw IllegalStateException(res.message)
        }

        streamMessage(
            message = message,
            conversationContext = conversationContext,
            anthropicApiKey = apiKey,
            model = model,
            maxTokens = maxTokens,
        ).collect { trySend(it) }
    }
        .flowOn(Dispatchers.IO)
        .also {
            Log.d(tag, "Created Claude SSE stream flow")
        }

    /**
     * API-key based API (no Keystore access). Prefer this from orchestrators that cache keys.
     */
    fun streamMessage(
        message: String,
        conversationContext: List<ConversationTurn> = emptyList(),
        anthropicApiKey: String,
        model: String = "claude-sonnet-4-20250514",
        maxTokens: Int = 800,
        maxRetries: Int = 2,
        retryDelayMs: Long = 1_000L,
    ): Flow<DeltaEvent> = channelFlow {

        val trimmedContext = conversationContext.takeLast(10)
        val messages = buildList {
            trimmedContext.forEach { turn ->
                add(mapOf("role" to turn.role, "content" to turn.content))
            }
            add(mapOf("role" to "user", "content" to message))
        }

        val reqObj = mapOf(
            "model" to model,
            "max_tokens" to maxTokens,
            "stream" to true,
            "system" to "You are Jack, a voice assistant. Answer concisely - responses will be read aloud. No filler phrases.",
            "messages" to messages,
        )

        val bodyJson = gson.toJson(reqObj)

        val messageId = messageIdGen.getAndIncrement()
        val full = StringBuilder()
        var seq = 0
        var emittedAny = false

        fun emitDelta(delta: String) {
            if (delta.isEmpty()) return
            emittedAny = true
            full.append(delta)

            _streamingTokenEvents.tryEmit(
                StreamingTokenEvent(
                    messageId = messageId,
                    token = delta,
                    chunk = full.toString(),
                    timestamp = SystemClock.elapsedRealtimeNanos(),
                    sequenceId = seq++,
                    isComplete = false,
                )
            )

            trySend(
                DeltaEvent(
                    messageId = messageId,
                    delta = delta,
                    fullText = full.toString(),
                    isComplete = false,
                )
            )
        }

        fun emitComplete() {
            _streamingTokenEvents.tryEmit(
                StreamingTokenEvent(
                    messageId = messageId,
                    token = "",
                    chunk = full.toString(),
                    timestamp = SystemClock.elapsedRealtimeNanos(),
                    sequenceId = seq++,
                    isComplete = true,
                )
            )
            trySend(
                DeltaEvent(
                    messageId = messageId,
                    delta = "",
                    fullText = full.toString(),
                    isComplete = true,
                )
            )
        }

        var attempt = 0
        while (true) {
            attempt++

            try {
                var retryThisAttempt = false

                val req = Request.Builder()
                    .url("https://api.anthropic.com/v1/messages")
                    .header("x-api-key", anthropicApiKey)
                    .header("anthropic-version", "2023-06-01")
                    .header("content-type", "application/json")
                    .header("accept", "text/event-stream")
                    .post(bodyJson.toRequestBody("application/json".toMediaType()))
                    .build()

                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val code = resp.code
                        val retryable = (code == 429 || code == 529)
                        val msg = resp.body?.string()?.take(500)

                        if (!emittedAny && retryable && attempt <= (1 + maxRetries)) {
                            retryThisAttempt = true
                            return@use
                        }

                        throw IOException("Claude API error $code: ${msg ?: resp.message}")
                    }

                    val source = resp.body?.source() ?: throw IOException("Empty SSE response")

                    var eventName: String? = null
                    val dataBuf = StringBuilder()

                    fun processEvent(ev: String?, data: String): Boolean {
                        if (data == "[DONE]") return true

                        val json = try {
                            JsonParser.parseString(data).asJsonObject
                        } catch (_: Throwable) {
                            null
                        }

                        val deltaText = try {
                            json?.getAsJsonObject("delta")?.get("text")?.asString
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
                            line.startsWith("event:") -> eventName = line.removePrefix("event:").trim()
                            line.startsWith("data:") -> {
                                val part = line.removePrefix("data:").trimStart()
                                if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                                dataBuf.append(part)
                            }
                        }
                    }

                    if (!sawStop) emitComplete()
                }

                if (retryThisAttempt) {
                    delay(retryDelayMs)
                    continue
                }

                // Success path (or completion emitted). Break out.
                break
            } catch (t: Throwable) {
                val shouldRetry = !emittedAny && attempt <= (1 + maxRetries)
                if (shouldRetry) {
                    delay(retryDelayMs)
                    continue
                }
                throw t
            }
        }
    }
        .flowOn(Dispatchers.IO)
        .also {
            Log.d(tag, "Created Claude SSE stream flow")
        }
}
