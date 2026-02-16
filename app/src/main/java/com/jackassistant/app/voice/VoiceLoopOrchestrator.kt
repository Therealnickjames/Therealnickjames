package com.jackassistant.app.voice

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.fragment.app.FragmentActivity
import com.jackassistant.app.audio.AudioConstants
import com.jackassistant.app.audio.AudioLevelEvent
import com.jackassistant.app.audio.AudioPlaybackManager
import com.jackassistant.app.data.repository.MarkdownNoteStore
import com.jackassistant.app.network.ClaudeStreamingClient
import com.jackassistant.app.network.ConnectionManager
import com.jackassistant.app.network.ConversationTurn
import com.jackassistant.app.network.SttStreamingClient
import com.jackassistant.app.network.StreamingTokenEvent
import com.jackassistant.app.network.TtsStreamingClient
import com.jackassistant.app.routing.DefaultIntentRouter
import com.jackassistant.app.routing.IntentRouter
import com.jackassistant.app.routing.LocalFastPathResponder
import com.jackassistant.app.routing.RoutingDecision
import com.jackassistant.app.routing.RoutingPath
import com.jackassistant.app.routing.RoutingSettings
import com.jackassistant.app.security.KeystoreManager
import com.jackassistant.app.security.KeystoreResult
import com.jackassistant.app.security.getAnthropicApiKey
import com.jackassistant.app.security.getOpenAiApiKey
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * End-to-end streaming voice loop orchestrator:
 *
 * Mic → OpenAI Realtime STT → Claude streaming (SSE) → sentence chunking → OpenAI TTS (opus) → playback.
 */
class VoiceLoopOrchestrator(
    appContext: Context,
    private val scope: CoroutineScope,
    private val connectionManager: ConnectionManager,
    private val keystoreManager: KeystoreManager,
    private val markdownNoteStore: MarkdownNoteStore,
    private val intentRouter: IntentRouter = DefaultIntentRouter(),
    private val onTurnCompleted: (suspend (userTranscript: String, assistantText: String) -> Unit)? = null,
    private val tag: String = "VoiceLoopOrchestrator",
) {

    private data class FastSpeculation(
        val detectedIntent: String?,
        val responseText: String,
        val stream: TtsStreamingClient.TtsStream,
    )

    sealed class State {
        data object Idle : State()
        data class Listening(val partialTranscript: String = "") : State()
        data class Thinking(val finalTranscript: String) : State()
        data class Speaking(val finalTranscript: String) : State()
        data class Error(val message: String, val throwable: Throwable? = null) : State()
    }

    private val appContext = appContext.applicationContext

    private val sttClient = SttStreamingClient(
        appContext = this.appContext,
        scope = scope,
        connectionManager = connectionManager,
    )

    private val claudeClient = ClaudeStreamingClient(
        httpClient = connectionManager.httpClient,
        keystoreManager = keystoreManager,
    )

    private val ttsClient = TtsStreamingClient(
        keystoreManager = keystoreManager,
        httpClient = connectionManager.httpClient,
    )

    private val playbackManager = AudioPlaybackManager(
        appContext = this.appContext,
        scope = scope,
    )

    val audioLevelEvents: Flow<AudioLevelEvent> = sttClient.audioLevelEvents
    val streamingTokenEvents: Flow<StreamingTokenEvent> = claudeClient.streamingTokenEvents

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val conversationTurns = ArrayDeque<ConversationTurn>(/* initialCapacity= */ 12)
    private val recentAudioLevels = ArrayDeque<AudioLevelEvent>(/* initialCapacity= */ 48)
    private val fastPathResponder = LocalFastPathResponder(markdownNoteStore)
    private val routingPrefs = RoutingSettings.prefs(this.appContext)

    private var mainJob: Job? = null
    private var activeTurnJob: Job? = null
    private var currentEndpointingSilenceMs: Long = -1L
    private var activeFastSpeculation: FastSpeculation? = null

    private var lastActivityForKeys: FragmentActivity? = null

    // Cached for the current orchestrator run (set in start()).
    private var cachedOpenAiApiKey: String? = null
    private var cachedAnthropicApiKey: String? = null

    fun start(activity: FragmentActivity? = null) {
        lastActivityForKeys = activity

        if (mainJob?.isActive == true) return

        mainJob = scope.launch {
            val partial = StringBuilder()
            var partialRoutingDecision = RoutingDecision(
                path = RoutingPath.UNDECIDED,
                confidence = 0f,
                detectedIntent = null,
                shouldPrewarm = false,
            )
            var prewarmedForCurrentUtterance = false
            var currentEndpointingMode: String? = null

            fun setListening() {
                partial.setLength(0)
                partialRoutingDecision = RoutingDecision(
                    path = RoutingPath.UNDECIDED,
                    confidence = 0f,
                    detectedIntent = null,
                    shouldPrewarm = false,
                )
                prewarmedForCurrentUtterance = false
                clearFastSpeculation(reason = "set-listening")
                _state.value = State.Listening(partialTranscript = "")
            }

            fun maybeStartFastSpeculation(
                partialText: String,
                decision: RoutingDecision,
            ) {
                val cfg = RoutingSettings.load(routingPrefs)
                if (!cfg.fastSpeculativeEnabled) {
                    clearFastSpeculation(reason = "disabled")
                    return
                }

                val normalized = partialText.trim()
                val canSpeculate =
                    decision.path == RoutingPath.FAST &&
                        decision.confidence >= cfg.fastSpeculativeMinConfidence &&
                        normalized.length >= cfg.fastSpeculativeMinPartialChars

                if (!canSpeculate) {
                    return
                }

                val local = fastPathResponder.tryRespond(
                    transcript = normalized,
                    detectedIntent = decision.detectedIntent,
                )?.trim().orEmpty()

                if (local.isBlank()) return

                val existing = activeFastSpeculation
                if (existing != null &&
                    existing.responseText == local &&
                    existing.detectedIntent == decision.detectedIntent
                ) {
                    return
                }

                val openAiKey = cachedOpenAiApiKey ?: return
                clearFastSpeculation(reason = "replace")

                val stream = ttsClient.startSynthesizeOpusStream(
                    text = local,
                    openAiApiKey = openAiKey,
                    scope = this@VoiceLoopOrchestrator.scope,
                )

                activeFastSpeculation = FastSpeculation(
                    detectedIntent = decision.detectedIntent,
                    responseText = local,
                    stream = stream,
                )

                Log.d(
                    tag,
                    "fast_speculation_start intent=${decision.detectedIntent} confidence=${decision.confidence} partialChars=${normalized.length}",
                )
            }

            fun applyEndpointingSilence(
                silenceMs: Long,
                mode: String,
            ) {
                val clamped = silenceMs.coerceIn(300L, 2500L)
                val modeChanged = currentEndpointingMode != mode
                if (currentEndpointingSilenceMs == clamped && !modeChanged) return

                if (modeChanged) {
                    currentEndpointingMode = mode
                    LatencyTelemetry.record("endpointing_mode_count_$mode", 1L)
                    Log.d(tag, "endpointing_mode mode=$mode")
                }

                val updated = sttClient.updateEndpointingSilenceMs(clamped)
                currentEndpointingSilenceMs = clamped
                if (updated) {
                    Log.d(tag, "endpointing_update silenceMs=$clamped")
                }
            }

            fun maybeApplyAdaptiveEndpointing(
                partialText: String,
                decision: RoutingDecision,
            ) {
                val cfg = RoutingSettings.load(routingPrefs)
                if (!cfg.adaptiveEndpointingEnabled) {
                    applyEndpointingSilence(cfg.endpointingDefaultSilenceMs, mode = "default")
                    return
                }

                val hasSufficientPartial = partialText.trim().length >= 8
                val isHighConfidence = decision.confidence >= cfg.endpointingHighConfidenceMin

                val (mode, targetSilenceMs) = when {
                    hasSufficientPartial && isHighConfidence && decision.path == RoutingPath.FAST ->
                        "fast" to cfg.endpointingFastSilenceMs

                    hasSufficientPartial && isHighConfidence ->
                        "high_confidence" to cfg.endpointingHighConfidenceSilenceMs

                    else -> "default" to cfg.endpointingDefaultSilenceMs
                }

                applyEndpointingSilence(targetSilenceMs, mode = mode)
            }

            try {
                // Cache API keys once per orchestrator run (avoid prompting/keystore I/O per request).
                cachedAnthropicApiKey = when (val r = keystoreManager.getAnthropicApiKey(activity = lastActivityForKeys)) {
                    is KeystoreResult.Success<String> -> r.data
                    is KeystoreResult.Error<String> -> {
                        _state.value = State.Error(r.message)
                        return@launch
                    }
                }

                cachedOpenAiApiKey = when (val r = keystoreManager.getOpenAiApiKey(activity = lastActivityForKeys)) {
                    is KeystoreResult.Success<String> -> r.data
                    is KeystoreResult.Error<String> -> {
                        _state.value = State.Error(r.message)
                        return@launch
                    }
                }

                setListening()

                val ok = sttClient.start()
                if (!ok) {
                    _state.value = State.Error("Failed to start microphone streaming")
                    return@launch
                }

                applyEndpointingSilence(
                    RoutingSettings.load(routingPrefs).endpointingDefaultSilenceMs,
                    mode = "default",
                )

                // Partial deltas: append for optional UI display.
                launch {
                    sttClient.partialDeltas.collect { delta ->
                        if (activeTurnJob?.isActive == true) return@collect
                        if (delta.isBlank()) return@collect
                        partial.append(delta)

                        val decision = intentRouter.onPartialTranscript(
                            partial = partial.toString(),
                            isFinal = false,
                        )
                        partialRoutingDecision = decision
                        maybeApplyAdaptiveEndpointing(partial.toString(), decision)
                        maybeStartFastSpeculation(partial.toString(), decision)
                        if (decision.shouldPrewarm && !prewarmedForCurrentUtterance) {
                            prewarmedForCurrentUtterance = true
                            connectionManager.prewarm()
                        }

                        _state.value = State.Listening(partialTranscript = partial.toString())
                    }
                }

                launch {
                    sttClient.audioLevelEvents.collect { ev ->
                        synchronized(recentAudioLevels) {
                            recentAudioLevels.addLast(ev)

                            val cutoff = ev.elapsedMs - AudioConstants.BARGE_IN_RECENT_AUDIO_BUFFER_MS
                            while (recentAudioLevels.isNotEmpty() && recentAudioLevels.first.elapsedMs < cutoff) {
                                recentAudioLevels.removeFirst()
                            }
                        }
                    }
                }

                // Final transcripts: drive the rest of the loop.
                sttClient.finalTranscripts.collect { transcript ->
                    val clean = transcript.trim()
                    if (clean.isBlank()) return@collect

                    // Barge-in: if a turn is in-flight, interrupt it and pivot to the new utterance.
                    if (activeTurnJob?.isActive == true) {
                        if (!shouldAllowBargeIn(clean, activeTurn = true)) {
                            Log.d(tag, "Ignored likely echo transcript during active turn: $clean")
                            return@collect
                        }
                        interruptActiveTurn(reason = "barge-in")
                    }

                    val turnJob = launch {
                        try {
                            val finalDecision = intentRouter.onPartialTranscript(partial = clean, isFinal = true)
                            val mergedDecision = if (partialRoutingDecision.path != RoutingPath.UNDECIDED) {
                                partialRoutingDecision
                            } else {
                                finalDecision
                            }

                            maybeApplyAdaptiveEndpointing(clean, mergedDecision)

                            handleFinalTranscript(clean, mergedDecision)
                        } catch (_: CancellationException) {
                            // Expected for barge-in / stop.
                        } catch (t: Throwable) {
                            Log.e(tag, "Voice turn failed", t)
                            _state.value = State.Error("Voice turn failed: ${t.message}", t)
                        } finally {
                            val thisJob = this.coroutineContext[Job]
                            val wasCurrentTurn = (activeTurnJob === thisJob)
                            if (wasCurrentTurn) {
                                activeTurnJob = null
                            }

                            if (wasCurrentTurn && mainJob?.isActive == true && _state.value !is State.Error) {
                                setListening()
                            }
                        }
                    }

                    activeTurnJob = turnJob
                }
            } catch (_: CancellationException) {
                // Normal stop.
            } catch (t: Throwable) {
                Log.e(tag, "Voice loop crashed", t)
                _state.value = State.Error("Voice loop crashed: ${t.message}", t)
            } finally {
                try {
                    sttClient.stop()
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun stop() {
        interruptActiveTurn(reason = "orchestrator-stop")
        clearFastSpeculation(reason = "orchestrator-stop")

        try {
            mainJob?.cancel()
        } catch (_: Throwable) {
        } finally {
            mainJob = null
        }

        try {
            sttClient.stop()
        } catch (_: Throwable) {
        }

        try {
            playbackManager.stop()
        } catch (_: Throwable) {
        }

        _state.value = State.Idle
    }

    private fun interruptActiveTurn(reason: String) {
        clearFastSpeculation(reason = reason)

        val job = activeTurnJob
        if (job?.isActive == true) {
            try {
                playbackManager.stop()
            } catch (_: Throwable) {
            }

            try {
                job.cancel(CancellationException(reason))
            } catch (_: Throwable) {
            }
        }
    }

    private fun shouldAllowBargeIn(transcript: String, activeTurn: Boolean): Boolean {
        val routeType = playbackManager.route.value.type
        val profile = AudioConstants.bargeInProfileForRoute(routeType)

        val normalized = transcript
            .lowercase(Locale.US)
            .replace(Regex("\\s+"), " ")
            .trim()

        val wordCount = normalized
            .split(' ')
            .count { it.isNotBlank() }

        if (normalized.length < profile.minChars || wordCount < profile.minWords) {
            if (activeTurn) {
                Log.d(
                    tag,
                    "barge_in_reject reason=text route=$routeType chars=${normalized.length}/${profile.minChars} words=$wordCount/${profile.minWords}",
                )
            }
            return false
        }

        val snapshot = synchronized(recentAudioLevels) { recentAudioLevels.toList() }
        if (snapshot.isEmpty()) {
            if (activeTurn) {
                Log.d(tag, "barge_in_reject reason=no_audio_window route=$routeType")
            }
            return false
        }

        val windowed = run {
            val lastElapsedMs = snapshot.last().elapsedMs
            val cutoff = lastElapsedMs - profile.recentAudioWindowMs
            snapshot.filter { it.elapsedMs >= cutoff }
        }
        if (windowed.isEmpty()) {
            if (activeTurn) {
                Log.d(tag, "barge_in_reject reason=empty_window route=$routeType windowMs=${profile.recentAudioWindowMs}")
            }
            return false
        }

        val vadActiveFrames = windowed.count { it.vadActive }
        val peakDbfs = windowed.maxOf { it.levelDbfs }
        val accepted = vadActiveFrames >= profile.minRecentVadActiveFrames && peakDbfs >= profile.minRecentPeakDbfs

        if (activeTurn) {
            if (accepted) {
                Log.d(
                    tag,
                    "barge_in_accept route=$routeType chars=${normalized.length} words=$wordCount vad=$vadActiveFrames/${profile.minRecentVadActiveFrames} peakDbfs=$peakDbfs/${profile.minRecentPeakDbfs} windowMs=${profile.recentAudioWindowMs}",
                )
            } else {
                Log.d(
                    tag,
                    "barge_in_reject reason=audio route=$routeType vad=$vadActiveFrames/${profile.minRecentVadActiveFrames} peakDbfs=$peakDbfs/${profile.minRecentPeakDbfs} windowMs=${profile.recentAudioWindowMs}",
                )
            }
        }

        return accepted
    }

    private suspend fun handleFinalTranscript(
        transcript: String,
        routingDecision: RoutingDecision,
    ) {
        Log.d(tag, "Final transcript: $transcript")

        val turnStartNanos = SystemClock.elapsedRealtimeNanos()
        val firstClaudeDeltaNanos = AtomicLong(0L)
        val firstTtsByteNanos = AtomicLong(0L)
        val firstPlaybackNanos = AtomicLong(0L)

        _state.value = State.Thinking(finalTranscript = transcript)

        refreshCachedApiKeysIfPossible()

        val fastPathMinConfidence = RoutingSettings.load(routingPrefs).fastPathMinConfidence

        if (routingDecision.path == RoutingPath.FAST && routingDecision.confidence >= fastPathMinConfidence) {
            val local = fastPathResponder.tryRespond(
                transcript = transcript,
                detectedIntent = routingDecision.detectedIntent,
            )

            if (!local.isNullOrBlank()) {
                val speculation = activeFastSpeculation
                if (speculation != null &&
                    speculation.responseText == local &&
                    speculation.detectedIntent == routingDecision.detectedIntent
                ) {
                    Log.d(
                        tag,
                        "fast_speculation_reuse intent=${routingDecision.detectedIntent} confidence=${routingDecision.confidence}",
                    )
                    activeFastSpeculation = null
                    playAssistantTextFromStream(
                        transcript = transcript,
                        assistantText = local,
                        stream = speculation.stream,
                    )
                    return
                }

                clearFastSpeculation(reason = "fast-direct")
                Log.d(tag, "route_selected path=FAST intent=${routingDecision.detectedIntent} confidence=${routingDecision.confidence}")
                playAssistantText(transcript = transcript, assistantText = local)
                return
            }
        }

        if (routingDecision.path == RoutingPath.FAST && routingDecision.confidence < fastPathMinConfidence) {
            Log.d(
                tag,
                "route_fallback reason=low_fast_confidence confidence=${routingDecision.confidence} threshold=$fastPathMinConfidence intent=${routingDecision.detectedIntent}",
            )
        }

        clearFastSpeculation(reason = "full-path")

        Log.d(tag, "route_selected path=FULL intent=${routingDecision.detectedIntent} confidence=${routingDecision.confidence}")

        val context = conversationTurns.toList().takeLast(10)

        val assistantFullText = StringBuilder()
        val sentenceChunker = SentenceChunker()

        val openAiKey = cachedOpenAiApiKey
            ?: throw IllegalStateException("OpenAI API key not cached (did you call start()?)")
        val anthropicKey = cachedAnthropicApiKey
            ?: throw IllegalStateException("Anthropic API key not cached (did you call start()?)")

        coroutineScope {
            val sentences = Channel<String>(capacity = Channel.UNLIMITED)

            val writerJobs = ArrayList<Job>(16)
            val firstQueued = CompletableDeferred<Unit>()
            var ttsFailureCount = 0
            val ttsScope = CoroutineScope(this.coroutineContext + SupervisorJob(this.coroutineContext[Job]))

            val enqueueJob = launch {
                var enqueued = 0

                for (s in sentences) {
                    val clean = s.trim()
                    if (clean.isBlank()) continue

                    val stream = ttsClient.startSynthesizeOpusStream(
                        text = clean,
                        openAiApiKey = openAiKey,
                        scope = ttsScope,
                        onFirstAudioByte = {
                            firstTtsByteNanos.compareAndSet(0L, SystemClock.elapsedRealtimeNanos())
                        },
                    )
                    writerJobs.add(stream.job)
                    stream.job.invokeOnCompletion { t ->
                        if (t != null && t !is CancellationException) {
                            ttsFailureCount++
                            Log.w(tag, "TTS stream failed for chunk; continuing turn", t)
                        }
                    }

                    val item = androidx.media3.common.MediaItem.Builder()
                        .setUri(stream.mediaItemUri)
                        .setMimeType(stream.mimeType)
                        .build()

                    if (enqueued == 0) {
                        playbackManager.beginQueue(mimeType = stream.mimeType, autoPlay = true)
                        playbackManager.enqueue(item)
                        firstQueued.complete(Unit)
                    } else {
                        playbackManager.enqueue(item)
                    }

                    enqueued++
                }
            }

            val speakingJob = launch {
                firstQueued.await()

                // Requirement: enter SPEAKING when the first chunk starts playing.
                playbackManager.awaitFirstPlaying()
                firstPlaybackNanos.compareAndSet(0L, SystemClock.elapsedRealtimeNanos())
                _state.value = State.Speaking(finalTranscript = transcript)
            }

            try {
                claudeClient.streamMessage(
                    message = transcript,
                    conversationContext = context,
                    anthropicApiKey = anthropicKey,
                ).collect { ev ->
                    if (ev.isComplete) {
                        assistantFullText.setLength(0)
                        assistantFullText.append(ev.fullText)

                        val tail = sentenceChunker.flushRemainder()
                        if (tail.isNotBlank()) {
                            sentences.trySend(tail)
                        }
                        sentences.close()
                        return@collect
                    }

                    if (ev.delta.isNotEmpty()) {
                        firstClaudeDeltaNanos.compareAndSet(0L, SystemClock.elapsedRealtimeNanos())

                        assistantFullText.setLength(0)
                        assistantFullText.append(ev.fullText)

                        val completed = sentenceChunker.push(ev.delta)
                        for (s in completed) {
                            sentences.trySend(s)
                        }
                    }
                }

                // If the stream ended without explicit completion, still close sentence pipeline.
                val tail = sentenceChunker.flushRemainder()
                if (tail.isNotBlank()) {
                    sentences.trySend(tail)
                }
                sentences.close()

                enqueueJob.join()

                writerJobs.forEach { it.join() }

                // If we never enqueued any audio, don't wait for playback.
                if (firstQueued.isCompleted) {
                    playbackManager.awaitPlaylistEnded()
                }

                if (!firstQueued.isCompleted && ttsFailureCount > 0) {
                    throw IllegalStateException("TTS unavailable for this response")
                }

                if (!firstQueued.isCompleted) {
                    speakingJob.cancel()
                } else {
                    speakingJob.join()
                }

                if (ttsFailureCount > 0) {
                    Log.w(tag, "Turn completed with $ttsFailureCount missing TTS chunk(s)")
                }
            } finally {
                try {
                    sentences.close()
                } catch (_: Throwable) {
                }

                try {
                    ttsScope.cancel()
                } catch (_: Throwable) {
                }

                try {
                    speakingJob.cancel()
                } catch (_: Throwable) {
                }
            }
        }

        val assistantText = assistantFullText.toString().trim()

        val turnEndNanos = SystemClock.elapsedRealtimeNanos()
        fun deltaMs(mark: AtomicLong): Long? {
            val v = mark.get()
            return if (v == 0L) null else (v - turnStartNanos) / 1_000_000L
        }
        val claudeFirstDeltaMs = deltaMs(firstClaudeDeltaNanos)
        val ttsFirstByteMs = deltaMs(firstTtsByteNanos)
        val playbackFirstMs = deltaMs(firstPlaybackNanos)
        val totalTurnMs = (turnEndNanos - turnStartNanos) / 1_000_000L

        Log.d(
            tag,
            "latency_turn transcriptChars=${transcript.length} claudeFirstDeltaMs=${claudeFirstDeltaMs ?: -1} ttsFirstByteMs=${ttsFirstByteMs ?: -1} firstPlaybackMs=${playbackFirstMs ?: -1} totalTurnMs=$totalTurnMs",
        )

        claudeFirstDeltaMs?.let { LatencyTelemetry.record("turn_claude_first_delta_ms", it) }
        ttsFirstByteMs?.let { LatencyTelemetry.record("turn_tts_first_byte_ms", it) }
        playbackFirstMs?.let { LatencyTelemetry.record("turn_first_playback_ms", it) }
        LatencyTelemetry.record("turn_total_ms", totalTurnMs)

        // Update rolling context.
        conversationTurns.addLast(ConversationTurn(role = "user", content = transcript))
        conversationTurns.addLast(ConversationTurn(role = "assistant", content = assistantText))
        while (conversationTurns.size > 10) conversationTurns.removeFirst()

        // Let caller persist/log the turn.
        try {
            onTurnCompleted?.invoke(transcript, assistantText)
        } catch (t: Throwable) {
            Log.w(tag, "onTurnCompleted failed", t)
        }
    }

    private suspend fun playAssistantText(
        transcript: String,
        assistantText: String,
    ) {
        val text = assistantText.trim()
        if (text.isBlank()) return

        val openAiKey = cachedOpenAiApiKey
            ?: throw IllegalStateException("OpenAI API key not cached (did you call start()?)")

        val chunks = SentenceChunker().run {
            buildList {
                addAll(push(text))
                addAll(flushIfPossible())
                val tail = flushRemainder()
                if (tail.isNotBlank()) add(tail)
            }
        }.ifEmpty { listOf(text) }

        coroutineScope {
            val writerJobs = ArrayList<Job>(chunks.size)
            val firstQueued = CompletableDeferred<Unit>()
            var ttsFailureCount = 0
            val ttsScope = CoroutineScope(this.coroutineContext + SupervisorJob(this.coroutineContext[Job]))

            chunks.forEachIndexed { index, chunk ->
                val stream = ttsClient.startSynthesizeOpusStream(
                    text = chunk,
                    openAiApiKey = openAiKey,
                    scope = ttsScope,
                )
                writerJobs.add(stream.job)
                stream.job.invokeOnCompletion { t ->
                    if (t != null && t !is CancellationException) {
                        ttsFailureCount++
                        Log.w(tag, "FAST TTS stream failed for chunk; continuing", t)
                    }
                }

                val item = androidx.media3.common.MediaItem.Builder()
                    .setUri(stream.mediaItemUri)
                    .setMimeType(stream.mimeType)
                    .build()

                if (index == 0) {
                    playbackManager.beginQueue(mimeType = stream.mimeType, autoPlay = true)
                    playbackManager.enqueue(item)
                    firstQueued.complete(Unit)
                } else {
                    playbackManager.enqueue(item)
                }
            }

            if (!firstQueued.isCompleted) return@coroutineScope

            playbackManager.awaitFirstPlaying()
            _state.value = State.Speaking(finalTranscript = transcript)

            writerJobs.forEach { it.join() }
            playbackManager.awaitPlaylistEnded()

            if (ttsFailureCount > 0) {
                Log.w(tag, "FAST response completed with $ttsFailureCount missing TTS chunk(s)")
            }

            ttsScope.cancel()
        }

        conversationTurns.addLast(ConversationTurn(role = "user", content = transcript))
        conversationTurns.addLast(ConversationTurn(role = "assistant", content = text))
        while (conversationTurns.size > 10) conversationTurns.removeFirst()

        try {
            onTurnCompleted?.invoke(transcript, text)
        } catch (t: Throwable) {
            Log.w(tag, "onTurnCompleted failed", t)
        }
    }

    private suspend fun playAssistantTextFromStream(
        transcript: String,
        assistantText: String,
        stream: TtsStreamingClient.TtsStream,
    ) {
        val text = assistantText.trim()
        if (text.isBlank()) return

        coroutineScope {
            val item = androidx.media3.common.MediaItem.Builder()
                .setUri(stream.mediaItemUri)
                .setMimeType(stream.mimeType)
                .build()

            playbackManager.beginQueue(mimeType = stream.mimeType, autoPlay = true)
            playbackManager.enqueue(item)

            playbackManager.awaitFirstPlaying()
            _state.value = State.Speaking(finalTranscript = transcript)

            stream.job.join()
            playbackManager.awaitPlaylistEnded()
        }

        conversationTurns.addLast(ConversationTurn(role = "user", content = transcript))
        conversationTurns.addLast(ConversationTurn(role = "assistant", content = text))
        while (conversationTurns.size > 10) conversationTurns.removeFirst()

        try {
            onTurnCompleted?.invoke(transcript, text)
        } catch (t: Throwable) {
            Log.w(tag, "onTurnCompleted failed", t)
        }
    }

    private fun clearFastSpeculation(reason: String) {
        val speculation = activeFastSpeculation ?: return
        activeFastSpeculation = null

        try {
            speculation.stream.job.cancel(CancellationException("fast-speculation-$reason"))
        } catch (_: Throwable) {
        }

        Log.d(tag, "fast_speculation_clear reason=$reason")
    }

    private suspend fun refreshCachedApiKeysIfPossible() {
        when (val openAiResult = keystoreManager.getOpenAiApiKey(activity = null)) {
            is KeystoreResult.Success -> {
                if (cachedOpenAiApiKey != openAiResult.data) {
                    cachedOpenAiApiKey = openAiResult.data
                    clearFastSpeculation(reason = "openai-key-rotated")
                    Log.d(tag, "Detected OpenAI key rotation; refreshed cached key")
                }
            }

            is KeystoreResult.Error -> {
                Log.w(tag, "OpenAI key refresh failed; continuing with cached key: ${openAiResult.message}")
            }
        }

        when (val anthropicResult = keystoreManager.getAnthropicApiKey(activity = null)) {
            is KeystoreResult.Success -> {
                if (cachedAnthropicApiKey != anthropicResult.data) {
                    cachedAnthropicApiKey = anthropicResult.data
                    Log.d(tag, "Detected Anthropic key rotation; refreshed cached key")
                }
            }

            is KeystoreResult.Error -> {
                Log.w(tag, "Anthropic key refresh failed; continuing with cached key: ${anthropicResult.message}")
            }
        }
    }

    /**
     * Sentence chunker designed for low-latency TTS overlap.
     *
     * Heuristics:
     * - Minimum chunk size before splitting on punctuation (reduces awkward micro-chunks).
     * - Split on ! ? or newline.
     * - Split on '.' except for common non-boundary cases (decimals, abbreviations).
     * - Keeps punctuation.
     */
    internal class SentenceChunker {
        private val buf = StringBuilder()

        private val minChunkLen = 12
        private val softClauseChunkLen = 24
        private val commonAbbreviations = setOf("Dr.", "Mr.", "Ms.", "Mrs.", "St.")

        fun push(delta: String): List<String> {
            if (delta.isEmpty()) return emptyList()
            buf.append(delta)
            return extract()
        }

        fun flushRemainder(): String {
            val out = buf.toString().trim()
            buf.setLength(0)
            return out
        }

        fun flushIfPossible(): List<String> = extract()

        private fun extract(): List<String> {
            val out = ArrayList<String>(2)

            while (true) {
                val idx = findBoundaryIndex(buf)
                if (idx < 0) break

                val sentence = buf.substring(0, idx + 1).trim()
                if (sentence.isNotBlank()) out.add(sentence)

                buf.delete(0, idx + 1)

                // Strip leading whitespace/newlines before next sentence.
                while (buf.isNotEmpty() && buf[0].isWhitespace()) {
                    buf.deleteCharAt(0)
                }
            }

            return out
        }

        private fun findBoundaryIndex(sb: StringBuilder): Int {
            for (i in 0 until sb.length) {
                val c = sb[i]

                if (c == '\n') return i

                if (c == '!' || c == '?') {
                    if (i + 1 >= minChunkLen) return i
                    continue
                }

                if (c == ',' || c == ';' || c == ':') {
                    if (i + 1 >= softClauseChunkLen) return i
                    continue
                }

                if (c == '.') {
                    if (i + 1 < minChunkLen) continue

                    // Do not split decimals like 3.14
                    if (i > 0 && i < sb.length - 1 && sb[i - 1].isDigit() && sb[i + 1].isDigit()) {
                        continue
                    }

                    // Do not split single-letter abbreviations like "U.S." or initials.
                    if (i > 0 && sb[i - 1].isUpperCase() && (i == 1 || !sb[i - 2].isLetter())) {
                        continue
                    }

                    // Do not split if the next non-whitespace char is lowercase (e.g., "e.g. this" / "i.e. that").
                    val next = nextNonWhitespaceChar(sb, i + 1)
                    if (next != null && next.isLowerCase()) {
                        continue
                    }

                    // Do not split common abbreviations.
                    if (isCommonAbbreviation(sb, i)) {
                        continue
                    }

                    return i
                }
            }

            return -1
        }

        private fun nextNonWhitespaceChar(sb: StringBuilder, startIndex: Int): Char? {
            var i = startIndex
            while (i < sb.length && sb[i].isWhitespace()) i++
            return if (i < sb.length) sb[i] else null
        }

        private fun isCommonAbbreviation(sb: StringBuilder, periodIndex: Int): Boolean {
            if (periodIndex <= 0) return false
            // Find the start of the token immediately before the period.
            var start = periodIndex - 1
            while (start > 0 && sb[start - 1].isLetter()) {
                start--
            }
            val token = sb.substring(start, periodIndex + 1)
            return token in commonAbbreviations
        }
    }
}
