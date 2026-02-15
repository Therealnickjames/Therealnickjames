package com.jackassistant.app.network

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.jackassistant.app.security.KeystoreManager
import com.jackassistant.app.security.KeystoreResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.logging.HttpLoggingInterceptor
import okio.ByteString
import org.json.JSONObject
import com.jackassistant.app.audio.Pcm16Resampler
import com.jackassistant.app.audio.SttAudioFormat
import com.jackassistant.app.audio.AudioConstants
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Week-1 foundation: a long-lived connection hub that owns OkHttp clients and persistent sockets.
 *
 * Goals:
 * - Avoid cold-start connection setup by pre-warming on app launch.
 * - Provide a persistent OpenAI WebSocket (Realtime) with keepalive + reconnect.
 * - Provide a shared OkHttpClient/connection pool for Anthropic SSE streaming and other HTTP calls.
 */
class ConnectionManager(
    private val appContext: Context,
    private val keystoreManager: KeystoreManager,
    private val tag: String = "ConnectionManager",
) {

    companion object {
        private const val HTTP_CONNECT_TIMEOUT_S = 30L
        private const val HTTP_READ_TIMEOUT_S = 60L
        private const val HTTP_WRITE_TIMEOUT_S = 60L

        private const val WS_CONNECT_TIMEOUT_S = 15L
        private const val WS_PING_INTERVAL_S = 20L
        private const val WS_RECONNECT_BASE_DELAY_MS = 500L
        private const val WS_RECONNECT_MAX_DELAY_MS = 15_000L

        // Executive decision (2026-02-15): Realtime transcription uses 24kHz PCM16 and this model.
        private const val OPENAI_REALTIME_MODEL_STT = "gpt-4o-mini-transcribe"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val loggingInterceptor = HttpLoggingInterceptor().apply {
        level = if ((appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            HttpLoggingInterceptor.Level.BASIC
        } else {
            HttpLoggingInterceptor.Level.NONE
        }
        redactHeader("Authorization")
        redactHeader("x-api-key")
        redactHeader("OpenAI-Beta")
    }

    /** Shared HTTP client: use for Retrofit + SSE streaming calls. */
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(HTTP_CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        .readTimeout(HTTP_READ_TIMEOUT_S, TimeUnit.SECONDS)
        .writeTimeout(HTTP_WRITE_TIMEOUT_S, TimeUnit.SECONDS)
        .addInterceptor(loggingInterceptor)
        .build()

    /** Dedicated WS client: infinite reads + keepalive pings. */
    private val wsClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(WS_CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(WS_PING_INTERVAL_S, TimeUnit.SECONDS)
        .build()

    // region OpenAI Realtime WS

    enum class OpenAiWsState { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING }

    private val _openAiWsState = MutableStateFlow(OpenAiWsState.DISCONNECTED)
    val openAiWsState: StateFlow<OpenAiWsState> = _openAiWsState.asStateFlow()

    data class OpenAiWsEvent(
        val timestampNanos: Long,
        val type: Type,
        val text: String? = null,
        val bytes: ByteString? = null,
        val throwable: Throwable? = null,
    ) {
        enum class Type { OPEN, TEXT, BYTES, CLOSING, CLOSED, FAILURE }
    }

    private val _openAiWsEvents = MutableSharedFlow<OpenAiWsEvent>(
        replay = 0,
        extraBufferCapacity = 256,
    )
    val openAiWsEvents = _openAiWsEvents.asSharedFlow()

    private val _sttPartialDeltas = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 256,
    )
    val sttPartialDeltas = _sttPartialDeltas.asSharedFlow()

    private val _sttFinalTranscripts = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 64,
    )
    val sttFinalTranscripts = _sttFinalTranscripts.asSharedFlow()

    private val wsSessionId = AtomicLong(1L)
    private var ws: WebSocket? = null
    private var reconnectJob: Job? = null
    @Volatile
    private var currentEndpointingSilenceMs: Long = AudioConstants.DEFAULT_SILENCE_DURATION_MS

    @Volatile
    private var shouldReconnect: Boolean = false

    /**
     * Connect to the OpenAI Realtime WebSocket (STT protocol).
     */
    fun connectOpenAiRealtimeIfPossible(
        model: String = OPENAI_REALTIME_MODEL_STT,
    ) {
        // Avoid duplicate connects.
        if (_openAiWsState.value == OpenAiWsState.CONNECTED || _openAiWsState.value == OpenAiWsState.CONNECTING) {
            return
        }

        if (!keystoreManager.hasApiKey("openai")) {
            Log.d(tag, "OpenAI key not set; skipping WS connect")
            return
        }

        scope.launch {
            val apiKey = when (val res = keystoreManager.getApiKey(service = "openai", activity = null)) {
                is KeystoreResult.Success -> res.data
                is KeystoreResult.Error -> {
                    Log.w(tag, "OpenAI key not readable: ${res.message}")
                    return@launch
                }
            }

            connectOpenAiRealtime(apiKey = apiKey, model = model)
        }
    }

    @Synchronized
    private fun connectOpenAiRealtime(
        apiKey: String,
        model: String,
    ) {
        shouldReconnect = true

        reconnectJob?.cancel()
        reconnectJob = null

        // Close any existing socket first.
        // IMPORTANT: we ignore callbacks from non-current sockets; see listener guards.
        try {
            ws?.close(1000, "reconnect")
        } catch (_: Throwable) {
        }
        ws = null

        val url = "wss://api.openai.com/v1/realtime?model=$model"

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            // Keep header for Realtime beta compatibility; safe even if ignored.
            .header("OpenAI-Beta", "realtime=v1")
            .build()

        _openAiWsState.value = OpenAiWsState.CONNECTING

        val session = wsSessionId.getAndIncrement()
        Log.i(tag, "Connecting OpenAI WS (session=$session) to $url")

        ws = wsClient.newWebSocket(req, object : WebSocketListener() {
            private fun isCurrentSocket(webSocket: WebSocket): Boolean = (ws === webSocket)

            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!isCurrentSocket(webSocket)) return

                _openAiWsState.value = OpenAiWsState.CONNECTED
                _openAiWsEvents.tryEmit(
                    OpenAiWsEvent(
                        timestampNanos = SystemClock.elapsedRealtimeNanos(),
                        type = OpenAiWsEvent.Type.OPEN,
                        text = "connected",
                    )
                )

                // Configure the session as transcription-only with 24kHz PCM16 input.
                // This is required for Realtime transcription sessions.
                val sessionUpdate = buildOpenAiTranscriptionSessionUpdateEventJson(
                    model = model,
                    silenceDurationMs = currentEndpointingSilenceMs,
                )
                val ok = try {
                    webSocket.send(sessionUpdate)
                } catch (_: Throwable) {
                    false
                }
                if (!ok) {
                    Log.w(tag, "Failed to send session.update")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!isCurrentSocket(webSocket)) return

                _openAiWsEvents.tryEmit(
                    OpenAiWsEvent(
                        timestampNanos = SystemClock.elapsedRealtimeNanos(),
                        type = OpenAiWsEvent.Type.TEXT,
                        text = text,
                    )
                )

                handleOpenAiRealtimeTextMessage(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (!isCurrentSocket(webSocket)) return

                _openAiWsEvents.tryEmit(
                    OpenAiWsEvent(
                        timestampNanos = SystemClock.elapsedRealtimeNanos(),
                        type = OpenAiWsEvent.Type.BYTES,
                        bytes = bytes,
                    )
                )
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (!isCurrentSocket(webSocket)) return

                _openAiWsEvents.tryEmit(
                    OpenAiWsEvent(
                        timestampNanos = SystemClock.elapsedRealtimeNanos(),
                        type = OpenAiWsEvent.Type.CLOSING,
                        text = "$code:$reason",
                    )
                )
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!isCurrentSocket(webSocket)) return

                _openAiWsState.value = OpenAiWsState.DISCONNECTED
                _openAiWsEvents.tryEmit(
                    OpenAiWsEvent(
                        timestampNanos = SystemClock.elapsedRealtimeNanos(),
                        type = OpenAiWsEvent.Type.CLOSED,
                        text = "$code:$reason",
                    )
                )

                if (shouldReconnect) {
                    scheduleReconnect(apiKey, model)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!isCurrentSocket(webSocket)) return

                _openAiWsState.value = OpenAiWsState.DISCONNECTED
                _openAiWsEvents.tryEmit(
                    OpenAiWsEvent(
                        timestampNanos = SystemClock.elapsedRealtimeNanos(),
                        type = OpenAiWsEvent.Type.FAILURE,
                        text = response?.message,
                        throwable = t,
                    )
                )
                Log.w(tag, "OpenAI WS failure (session=$session): ${t.message}")

                if (shouldReconnect) {
                    scheduleReconnect(apiKey, model)
                }
            }
        })
    }

    private fun buildOpenAiTranscriptionSessionUpdateEventJson(
        model: String,
        silenceDurationMs: Long,
    ): String {
        // Realtime transcription sessions are configured via session.update.
        // Ref: https://developers.openai.com/api/docs/guides/realtime-transcription
        val format = JSONObject()
            .put("type", "audio/pcm")
            .put("rate", SttAudioFormat.OUTPUT_SAMPLE_RATE_HZ)

        val transcription = JSONObject()
            .put("model", model)

        val turnDetection = JSONObject()
            .put("type", "server_vad")
            .put("silence_duration_ms", silenceDurationMs.coerceIn(300L, 2500L))

        val audioInput = JSONObject()
            .put("format", format)
            .put("transcription", transcription)
            .put("turn_detection", turnDetection)

        val audio = JSONObject()
            .put("input", audioInput)

        val session = JSONObject()
            .put("type", "transcription")
            .put("audio", audio)

        return JSONObject()
            .put("type", "session.update")
            .put("session", session)
            .toString()
    }

    fun updateOpenAiEndpointingSilenceMs(silenceDurationMs: Long): Boolean {
        val clamped = silenceDurationMs.coerceIn(300L, 2500L)
        currentEndpointingSilenceMs = clamped

        val socket = ws ?: return false
        val payload = buildOpenAiTranscriptionSessionUpdateEventJson(
            model = OPENAI_REALTIME_MODEL_STT,
            silenceDurationMs = clamped,
        )

        return try {
            socket.send(payload)
        } catch (_: Throwable) {
            false
        }
    }

    private fun handleOpenAiRealtimeTextMessage(text: String) {
        val obj = try {
            JSONObject(text)
        } catch (_: Throwable) {
            return
        }

        val type = obj.optString("type", "")

        // Robust handling across Realtime beta/GA + transcription session naming.
        when (type) {
            // Beta event naming (older docs)
            "response.audio_transcript.delta" -> emitSttDelta(obj)

            // GA event naming (realtime sessions)
            "response.output_audio_transcript.delta" -> emitSttDelta(obj)

            // Transcription sessions (recommended)
            "conversation.item.input_audio_transcription.delta" -> emitSttDelta(obj)

            "conversation.item.input_audio_transcription.completed" -> emitSttCompleted(obj)

            "error" -> {
                val msg = obj.optJSONObject("error")?.optString("message") ?: obj.optString("message")
                if (!msg.isNullOrEmpty()) {
                    Log.w(tag, "OpenAI Realtime error: $msg")
                }
            }
        }

        // Fallback heuristics in case event names evolve.
        if (type.contains("input_audio_transcription.delta")) {
            emitSttDelta(obj)
        }
        if (type.endsWith(".completed") && type.contains("input_audio_transcription")) {
            emitSttCompleted(obj)
        }
    }

    private fun emitSttDelta(obj: JSONObject) {
        val delta = obj.optString("delta", "")
        if (delta.isNotEmpty()) {
            _sttPartialDeltas.tryEmit(delta)
        }
    }

    private fun emitSttCompleted(obj: JSONObject) {
        val transcript = obj.optString("transcript", "")
        if (transcript.isNotEmpty()) {
            _sttFinalTranscripts.tryEmit(transcript)
        }
    }

    private fun scheduleReconnect(apiKey: String, model: String) {
        if (!shouldReconnect) return

        // If a reconnect job is already running, do not start another.
        if (reconnectJob?.isActive == true) return

        reconnectJob = scope.launch {
            _openAiWsState.value = OpenAiWsState.RECONNECTING

            var attempt = 0
            while (shouldReconnect) {
                val delayMs = min(
                    WS_RECONNECT_MAX_DELAY_MS,
                    WS_RECONNECT_BASE_DELAY_MS * (1L shl attempt.coerceAtMost(5)),
                )
                attempt++

                delay(delayMs)

                if (!shouldReconnect) {
                    _openAiWsState.value = OpenAiWsState.DISCONNECTED
                    return@launch
                }

                // Only reconnect if key still exists.
                if (!keystoreManager.hasApiKey("openai")) {
                    Log.d(tag, "OpenAI key removed; stopping reconnect loop")
                    _openAiWsState.value = OpenAiWsState.DISCONNECTED
                    return@launch
                }

                try {
                    connectOpenAiRealtime(apiKey = apiKey, model = model)
                    return@launch
                } catch (t: Throwable) {
                    Log.w(tag, "Reconnect attempt failed: ${t.message}")
                }
            }

            _openAiWsState.value = OpenAiWsState.DISCONNECTED
        }
    }

    fun sendOpenAiWsText(text: String): Boolean {
        val socket = ws ?: return false
        return try {
            socket.send(text)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * STT send API (Realtime): append a chunk of 24kHz PCM16 mono audio.
     *
     * JSON: {"type":"input_audio_buffer.append","audio":"<base64 pcm16 24k>"}
     */
    fun sendOpenAiSttAudioAppendBase64Pcm16_24k(base64Pcm16Le24k: String): Boolean {
        val payload = JSONObject()
            .put("type", "input_audio_buffer.append")
            .put("audio", base64Pcm16Le24k)
            .toString()

        return sendOpenAiWsText(payload)
    }

    /**
     * Convenience helper for Android mic capture (typically 16kHz PCM16 LE mono).
     * Resamples 16kHz → 24kHz (linear interpolation), base64 encodes (NO_WRAP), then sends
     * input_audio_buffer.append.
     */
    fun sendPcm16kFrame(pcm16le: ByteArray): Boolean {
        // Fast-fail so callers can drop frames when disconnected.
        if (ws == null) return false

        val resampled24k = Pcm16Resampler.resamplePcm16leMono16kTo24k(pcm16le)
        if (resampled24k.isEmpty()) return false

        val base64 = Base64.encodeToString(resampled24k, Base64.NO_WRAP)
        return sendOpenAiSttAudioAppendBase64Pcm16_24k(base64)
    }

    /**
     * Linear interpolation resampler for PCM16 LE mono.
     *
     * - Input: 16kHz
     * - Output: 24kHz
     */
    private fun resamplePcm16le16kTo24k(pcm16le: ByteArray): ByteArray {
        if (pcm16le.isEmpty()) return ByteArray(0)

        val inSampleCount = pcm16le.size / 2
        if (inSampleCount <= 0) return ByteArray(0)

        // Decode bytes to signed 16-bit samples.
        val inSamples = ShortArray(inSampleCount)
        var bi = 0
        for (si in 0 until inSampleCount) {
            val lo = pcm16le[bi].toInt() and 0xFF
            val hi = pcm16le[bi + 1].toInt() and 0xFF
            inSamples[si] = ((hi shl 8) or lo).toShort()
            bi += 2
        }

        // 16k → 24k is exactly 1.5×.
        val outSampleCount = (inSampleCount * 3) / 2
        if (outSampleCount <= 0) return ByteArray(0)

        if (inSampleCount == 1) {
            // Degenerate: just duplicate.
            val out = ByteArray(outSampleCount * 2)
            val v = inSamples[0].toInt()
            for (i in 0 until outSampleCount) {
                out[i * 2] = (v and 0xFF).toByte()
                out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            }
            return out
        }

        // Map [0, outSampleCount-1] to [0, inSampleCount-1] with endpoints aligned.
        val scale = (inSampleCount - 1).toFloat() / (outSampleCount - 1).toFloat()

        val outBytes = ByteArray(outSampleCount * 2)
        for (iOut in 0 until outSampleCount) {
            val x = iOut * scale
            val i0 = x.toInt().coerceIn(0, inSampleCount - 1)
            val i1 = (i0 + 1).coerceAtMost(inSampleCount - 1)
            val frac = x - i0

            val s0 = inSamples[i0].toInt()
            val s1 = inSamples[i1].toInt()
            val y = (s0 + (s1 - s0) * frac).roundToInt().coerceIn(-32768, 32767)

            val outIndex = iOut * 2
            outBytes[outIndex] = (y and 0xFF).toByte()
            outBytes[outIndex + 1] = ((y shr 8) and 0xFF).toByte()
        }

        return outBytes
    }

    fun disconnectOpenAiRealtime() {
        shouldReconnect = false

        reconnectJob?.cancel()
        reconnectJob = null

        val socket = ws
        ws = null

        try {
            socket?.close(1000, "client disconnect")
        } catch (_: Throwable) {
        }

        _openAiWsState.value = OpenAiWsState.DISCONNECTED
    }

    // endregion

    /**
     * Best-effort pre-warm that runs without requiring UI.
     *
     * - Warms HTTP connection pools via cheap HEAD requests.
     * - If OpenAI key is present, opens the persistent WS.
     */
    fun prewarm() {
        // Warm HTTP pools (TLS + DNS). We expect 404/405; that's fine.
        scope.launch {
            warmUrl("https://api.anthropic.com/")
            warmUrl("https://api.openai.com/")
        }

        // Warm WS if possible (requires key).
        connectOpenAiRealtimeIfPossible()
    }

    private suspend fun warmUrl(url: String) {
        try {
            val req = Request.Builder().url(url).head().build()
            httpClient.newCall(req).execute().use { _ -> }
            Log.d(tag, "Prewarm ok: $url")
        } catch (t: Throwable) {
            Log.d(tag, "Prewarm failed (non-fatal): $url (${t.message})")
        }
    }
}
