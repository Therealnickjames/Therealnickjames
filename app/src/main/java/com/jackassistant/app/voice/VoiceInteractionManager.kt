package com.jackassistant.app.voice

import android.content.Context
import android.util.Log
import androidx.fragment.app.FragmentActivity
import com.jackassistant.app.audio.AudioLevelEvent
import com.jackassistant.app.data.classifier.NoteClassifier
import com.jackassistant.app.data.repository.MarkdownNoteStore
import com.jackassistant.app.data.repository.NoteRepository
import com.jackassistant.app.network.ConnectionManager
import com.jackassistant.app.network.StreamingTokenEvent
import com.jackassistant.app.routing.RuleBasedIntentRouter
import com.jackassistant.app.security.KeystoreManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Coordinates the Week-1 streaming voice loop:
 * Mic (OpenAI Realtime STT) → Claude SSE streaming → sentence chunking → OpenAI TTS (opus) → playback.
 */
class VoiceInteractionManager(
    appContext: Context,
    private val scope: CoroutineScope,
    connectionManager: ConnectionManager,
    keystoreManager: KeystoreManager,
    private val noteRepository: NoteRepository,
    private val markdownNoteStore: MarkdownNoteStore,
    private val tag: String = "VoiceInteractionManager",
) {

    sealed class State {
        data object Idle : State()
        data class Listening(val partialTranscript: String = "") : State()
        data class Thinking(val finalTranscript: String) : State()
        data class Speaking(val finalTranscript: String) : State()
        data class Error(val message: String, val throwable: Throwable? = null) : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val orchestrator = VoiceLoopOrchestrator(
        appContext = appContext.applicationContext,
        scope = scope,
        connectionManager = connectionManager,
        keystoreManager = keystoreManager,
        conversationContextStore = ConversationContextStore(appContext.applicationContext),
        markdownNoteStore = markdownNoteStore,
        intentRouter = RuleBasedIntentRouter(appContext.applicationContext),
        onTurnCompleted = { userTranscript, assistantText ->
            // Auto-save classified note to Room (best-effort).
            try {
                val note = NoteClassifier.createClassifiedNote(
                    transcriptIn = userTranscript,
                    transcriptOut = assistantText,
                )
                noteRepository.insertNote(note)
            } catch (t: Throwable) {
                Log.w(tag, "Failed to auto-save classified note to Room", t)
            }

            // Auto-save smart markdown note (best-effort).
            try {
                markdownNoteStore.saveNote(
                    transcriptIn = userTranscript,
                    transcriptOut = assistantText,
                )
            } catch (t: Throwable) {
                Log.w(tag, "Failed to auto-save markdown note", t)
            }
        },
    )

    /** Real-time audio level events for waveform UI. */
    val audioLevelEvents: Flow<AudioLevelEvent> = orchestrator.audioLevelEvents

    /** Real-time LLM token events for live response rendering. */
    val streamingTokenEvents: Flow<StreamingTokenEvent> = orchestrator.streamingTokenEvents

    init {
        scope.launch {
            orchestrator.state.collect { s ->
                _state.value = when (s) {
                    VoiceLoopOrchestrator.State.Idle -> State.Idle
                    is VoiceLoopOrchestrator.State.Listening -> State.Listening(s.partialTranscript)
                    is VoiceLoopOrchestrator.State.Thinking -> State.Thinking(s.finalTranscript)
                    is VoiceLoopOrchestrator.State.Speaking -> State.Speaking(s.finalTranscript)
                    is VoiceLoopOrchestrator.State.Error -> State.Error(s.message, s.throwable)
                }
            }
        }
    }

    fun startVoiceLoop(activity: FragmentActivity? = null) {
        orchestrator.start(activity)
    }

    fun stop() {
        orchestrator.stop()
    }
}
