package com.jackassistant.app.ui.screens

import android.app.Application
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jackassistant.app.audio.AudioLevelEvent
import com.jackassistant.app.data.db.NoteEntity
import com.jackassistant.app.data.repository.MarkdownNoteStore
import com.jackassistant.app.data.repository.NoteRepository
import com.jackassistant.app.network.ConnectionManager
import com.jackassistant.app.network.StreamingTokenEvent
import com.jackassistant.app.security.KeystoreManager
import com.jackassistant.app.voice.VoiceInteractionManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    application: Application,
    private val noteRepository: NoteRepository,
    private val connectionManager: ConnectionManager,
    val keystoreManager: KeystoreManager,
    private val markdownNoteStore: MarkdownNoteStore,
) : AndroidViewModel(application) {

    private val voiceManager = VoiceInteractionManager(
        appContext = application.applicationContext,
        scope = viewModelScope,
        connectionManager = connectionManager,
        keystoreManager = keystoreManager,
        noteRepository = noteRepository,
        markdownNoteStore = markdownNoteStore,
    )

    val voiceState: StateFlow<VoiceInteractionManager.State> = voiceManager.state

    // UI streams
    val streamingTokenEvents: Flow<StreamingTokenEvent> = voiceManager.streamingTokenEvents
    val audioLevelEvents: Flow<AudioLevelEvent> = voiceManager.audioLevelEvents

    // Recent interactions — last 5 notes from DB
    val recentNotes: StateFlow<List<NoteEntity>> = noteRepository.getRecentNotes(5)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun startVoiceLoop(activity: FragmentActivity? = null) {
        voiceManager.startVoiceLoop(activity)
    }

    fun stop() {
        voiceManager.stop()
    }

    override fun onCleared() {
        super.onCleared()
        voiceManager.stop()
    }
}
