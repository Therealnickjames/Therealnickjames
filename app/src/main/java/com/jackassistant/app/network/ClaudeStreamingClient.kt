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

    data class ToolUse(
        val id: String,
        val name: String,
        val inputJson: String,
    )

    data class ToolResult(
        val toolUseId: String,
        val content: String,
    )

    data class DeltaEvent(
        val messageId: Long,
        val delta: String,
        val fullText: String,
        val isComplete: Boolean,
        val toolUses: List<ToolUse> = emptyList(),
        val stopReason: String? = null,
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
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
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
            systemPrompt = systemPrompt,
            model = model,
            maxTokens = maxTokens,
        ).collect { trySend(it) }
    }
        .flowOn(Dispatchers.IO)
        .also {
            Log.d(tag, "Created Claude SSE stream flow")
        }

    suspend fun warmup(
        anthropicApiKey: String,
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        model: String = "claude-sonnet-4-20250514",
    ): Boolean = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val reqObj = mapOf(
            "model" to model,
            "max_tokens" to 12,
            "stream" to false,
            "system" to systemPrompt,
            "messages" to listOf(
                mapOf("role" to "user", "content" to "Hi"),
            ),
        )

        val bodyJson = gson.toJson(reqObj)
        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", anthropicApiKey)
            .header("anthropic-version", "2023-06-01")
            .header("content-type", "application/json")
            .post(bodyJson.toRequestBody("application/json".toMediaType()))
            .build()

        return@withContext try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(tag, "Claude warmup failed code=${resp.code}")
                    false
                } else {
                    true
                }
            }
        } catch (t: Throwable) {
            Log.w(tag, "Claude warmup request failed", t)
            false
        }
    }

    /**
     * API-key based API (no Keystore access). Prefer this from orchestrators that cache keys.
     */
    fun streamMessage(
        message: String,
        conversationContext: List<ConversationTurn> = emptyList(),
        anthropicApiKey: String,
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        model: String = "claude-sonnet-4-20250514",
        maxTokens: Int = 800,
        maxRetries: Int = 2,
        retryDelayMs: Long = 1_000L,
    ): Flow<DeltaEvent> = channelFlow {

        val trimmedContext = conversationContext.takeLast(20)
        val messages = buildList<Map<String, Any>> {
            trimmedContext.forEach { turn ->
                add(mapOf("role" to turn.role, "content" to turn.content))
            }
            add(mapOf("role" to "user", "content" to message))
        }

        streamMessages(
            messages = messages,
            anthropicApiKey = anthropicApiKey,
            systemPrompt = systemPrompt,
            model = model,
            maxTokens = maxTokens,
            maxRetries = maxRetries,
            retryDelayMs = retryDelayMs,
        ).collect { trySend(it) }
    }
        .flowOn(Dispatchers.IO)
        .also {
            Log.d(tag, "Created Claude SSE stream flow")
        }

    fun streamToolFollowup(
        originalUserMessage: String,
        conversationContext: List<ConversationTurn> = emptyList(),
        toolUses: List<ToolUse>,
        toolResults: List<ToolResult>,
        anthropicApiKey: String,
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        model: String = "claude-sonnet-4-20250514",
        maxTokens: Int = 800,
        maxRetries: Int = 2,
        retryDelayMs: Long = 1_000L,
    ): Flow<DeltaEvent> = channelFlow {
        val trimmedContext = conversationContext.takeLast(20)
        val toolResultById = toolResults.associateBy { it.toolUseId }

        val assistantToolBlocks = buildList<Map<String, Any>> {
            toolUses.forEach { toolUse ->
                val inputElement = try {
                    JsonParser.parseString(toolUse.inputJson)
                } catch (_: Throwable) {
                    null
                }

                val base = mutableMapOf<String, Any>(
                    "type" to "tool_use",
                    "id" to toolUse.id,
                    "name" to toolUse.name,
                )
                if (inputElement != null) {
                    base["input"] = inputElement
                }
                add(base)
            }
        }

        val userToolResultBlocks = buildList<Map<String, Any>> {
            toolUses.forEach { toolUse ->
                val result = toolResultById[toolUse.id]
                val content = result?.content?.trim().takeUnless { it.isNullOrBlank() } ?: "Done"
                add(
                    mapOf(
                        "type" to "tool_result",
                        "tool_use_id" to toolUse.id,
                        "content" to content,
                    ),
                )
            }
        }

        val messages = buildList<Map<String, Any>> {
            trimmedContext.forEach { turn ->
                add(mapOf("role" to turn.role, "content" to turn.content))
            }
            add(mapOf("role" to "user", "content" to originalUserMessage))
            add(mapOf("role" to "assistant", "content" to assistantToolBlocks))
            add(mapOf("role" to "user", "content" to userToolResultBlocks))
        }

        streamMessages(
            messages = messages,
            anthropicApiKey = anthropicApiKey,
            systemPrompt = systemPrompt,
            model = model,
            maxTokens = maxTokens,
            maxRetries = maxRetries,
            retryDelayMs = retryDelayMs,
        ).collect { trySend(it) }
    }
        .flowOn(Dispatchers.IO)
        .also {
            Log.d(tag, "Created Claude tool follow-up SSE stream flow")
        }

    private fun streamMessages(
        messages: List<Map<String, Any>>,
        anthropicApiKey: String,
        systemPrompt: String,
        model: String,
        maxTokens: Int,
        maxRetries: Int,
        retryDelayMs: Long,
    ): Flow<DeltaEvent> = channelFlow {

        val tools = toolDefinitions()

        val reqObj = mapOf(
            "model" to model,
            "max_tokens" to maxTokens,
            "stream" to true,
            "system" to systemPrompt,
            "tool_choice" to mapOf("type" to "auto"),
            "tools" to tools,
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

        fun emitComplete(toolUses: List<ToolUse> = emptyList(), stopReason: String? = null) {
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
                    toolUses = toolUses,
                    stopReason = stopReason,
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
                    val pendingToolUses = ArrayList<ToolUse>(2)
                    var lastStopReason: String? = null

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

                        if (ev == "content_block_start") {
                            val block = try {
                                json?.getAsJsonObject("content_block")
                            } catch (_: Throwable) {
                                null
                            }

                            val blockType = try {
                                block?.get("type")?.asString
                            } catch (_: Throwable) {
                                null
                            }

                            if (blockType == "tool_use") {
                                val toolId = try {
                                    block?.get("id")?.asString
                                } catch (_: Throwable) {
                                    null
                                }.orEmpty()

                                val toolName = try {
                                    block?.get("name")?.asString
                                } catch (_: Throwable) {
                                    null
                                }.orEmpty()

                                val inputJson = try {
                                    block?.get("input")?.toString()
                                } catch (_: Throwable) {
                                    null
                                }.orEmpty()

                                if (toolId.isNotBlank() && toolName.isNotBlank() && inputJson.isNotBlank()) {
                                    pendingToolUses.add(
                                        ToolUse(
                                            id = toolId,
                                            name = toolName,
                                            inputJson = inputJson,
                                        ),
                                    )
                                }
                            }
                        }

                        if (ev == "message_delta") {
                            val stopReason = try {
                                json?.getAsJsonObject("delta")?.get("stop_reason")?.asString
                            } catch (_: Throwable) {
                                null
                            }
                            if (!stopReason.isNullOrBlank()) {
                                lastStopReason = stopReason
                            }
                        }

                        if (ev == "message_stop") {
                            emitComplete(toolUses = pendingToolUses.toList(), stopReason = lastStopReason)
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

                    if (!sawStop) emitComplete(toolUses = pendingToolUses.toList(), stopReason = lastStopReason)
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

    private fun toolDefinitions(): List<Map<String, Any>> {
        return listOf(
            mapOf(
                "name" to "set_timer",
                "description" to "Set a countdown timer",
                "input_schema" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "seconds" to mapOf("type" to "integer"),
                        "minutes" to mapOf("type" to "integer"),
                        "label" to mapOf("type" to "string"),
                    ),
                ),
            ),
            mapOf(
                "name" to "send_text",
                "description" to "Open a text message draft to a recipient",
                "input_schema" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "to" to mapOf("type" to "string"),
                        "body" to mapOf("type" to "string"),
                    ),
                    "required" to listOf("to"),
                ),
            ),
            mapOf(
                "name" to "check_weather",
                "description" to "Get current weather by city or coordinates",
                "input_schema" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "city" to mapOf("type" to "string"),
                        "latitude" to mapOf("type" to "number"),
                        "longitude" to mapOf("type" to "number"),
                    ),
                ),
            ),
            mapOf(
                "name" to "create_calendar_event",
                "description" to "Open calendar event creation with pre-filled details",
                "input_schema" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "title" to mapOf("type" to "string"),
                        "start_time_ms" to mapOf("type" to "integer"),
                        "end_time_ms" to mapOf("type" to "integer"),
                    ),
                    "required" to listOf("title", "start_time_ms"),
                ),
            ),
            mapOf(
                "name" to "control_media",
                "description" to "Control media playback",
                "input_schema" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "command" to mapOf("type" to "string"),
                    ),
                    "required" to listOf("command"),
                ),
            ),
            mapOf(
                "name" to "share_last_conversation",
                "description" to "Open Android share sheet for the latest saved Jack conversation",
                "input_schema" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "include_jack_reply" to mapOf("type" to "boolean"),
                    ),
                ),
            ),
        )
    }

    private companion object {
        const val DEFAULT_SYSTEM_PROMPT =
            "You are Jack, a voice assistant. Answer concisely because responses are read aloud. Use tools when needed for timers, messages, weather, calendar, media controls, or sharing the latest conversation."
    }
}
