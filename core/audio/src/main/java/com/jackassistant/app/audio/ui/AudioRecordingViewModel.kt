package com.jackassistant.app.audio.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jackassistant.app.audio.AudioRecordingManager
import kotlinx.coroutines.flow.StateFlow

class AudioRecordingViewModel(app: Application) : AndroidViewModel(app) {

    private val manager = AudioRecordingManager(
        appContext = app.applicationContext,
        scope = viewModelScope,
    )

    val state: StateFlow<AudioRecordingManager.State> = manager.state

    fun hasRecordPermission(): Boolean = manager.hasRecordAudioPermission()

    fun startRecording() {
        manager.start()
    }

    fun stopRecording() {
        manager.stop()
    }

    fun saveLastRecordingToCache() = manager.saveLastRecordingToCache()
}
