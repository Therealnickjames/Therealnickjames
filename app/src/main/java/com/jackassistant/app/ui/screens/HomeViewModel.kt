package com.jackassistant.app.ui.screens

import android.app.Application
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jackassistant.app.JackApplication
import com.jackassistant.app.audio.AudioLevelEvent
import com.jackassistant.app.data.db.AppDatabase
import com.jackassistant.app.data.db.NoteEntity
import com.jackassistant.app.data.repository.NoteRepository
import com.jackassistant.app.network.StreamingTokenEvent
import com.jackassistant.app.voice.VoiceInteractionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

class HomeViewModel(app: Application) : AndroidViewModel(app) {

    private val db = AppDatabase.getDatabase(app.applicationContext)
    private val noteRepository = NoteRepository(db.noteDao())

    private val jackApp = (app as JackApplication)

    private val voiceManager = VoiceInteractionManager(
        appContext = app.applicationContext,
        scope = viewModelScope,
        connectionManager = jackApp.connectionManager,
        keystoreManager = jackApp.keystoreManager,
        noteRepository = noteRepository,
        markdownNoteStore = jackApp.markdownNoteStore,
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
