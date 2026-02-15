package com.jackassistant.app.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File

class AudioRecordingManager(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val tag: String = "AudioRecordingManager",
) {

    sealed class State {
        data object Idle : State()
        data class Recording(
            val levelDbfs: Float,
            val elapsedMs: Long,
            val silenceMs: Long,
        ) : State()

        data object Stopping : State()

        data class Completed(
            val pcm16Le: ByteArray,
            val sampleRateHz: Int,
            val channels: Int,
            val encoding: Int,
            val savedFile: File? = null,
            val stoppedByVad: Boolean,
        ) : State()

        data class PermissionDenied(val permanentlyDenied: Boolean) : State()
        data object AudioFocusDenied : State()
        data class Error(val message: String, val throwable: Throwable? = null) : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _audioLevelEvents = MutableSharedFlow<AudioLevelEvent>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Real-time audio meter/VAD events (10–20ms cadence).
     *
     * This is intentionally separate from [state] so UI can render waveforms without forcing
     * state recomposition or needing to decode RecordingManager internal state.
     */
    val audioLevelEvents: Flow<AudioLevelEvent> = _audioLevelEvents.asSharedFlow()

    private var recordJob: Job? = null
    private var lastPcm: ByteArray? = null

    private fun readSilenceThresholdDbfsPreference(): Float {
        return try {
            val prefs = appContext.getSharedPreferences("jack_user_settings", Context.MODE_PRIVATE)
            prefs.getFloat(
                /* key = */ "silence_threshold_dbfs",
                /* defValue = */ AudioConstants.DEFAULT_SILENCE_THRESHOLD_DBFS,
            )
        } catch (t: Throwable) {
            Log.w(tag, "Failed to read silence threshold preference; using default", t)
            AudioConstants.DEFAULT_SILENCE_THRESHOLD_DBFS
        }
    }

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun start(
        silenceThresholdDbfs: Float = readSilenceThresholdDbfsPreference(),
        silenceDurationMs: Long = AudioConstants.DEFAULT_SILENCE_DURATION_MS,
        saveToFileForTesting: Boolean = true,
    ) {
        if (!hasRecordAudioPermission()) {
            _state.value = State.PermissionDenied(permanentlyDenied = false)
            return
        }

        if (recordJob?.isActive == true) return

        val focusController = AudioFocusController(appContext, onFocusLost = { _ ->
            // Stop immediately on any focus loss to handle calls/media interruptions.
            stop()
        })

        if (!focusController.requestFocus()) {
            focusController.abandonFocus()
            _state.value = State.AudioFocusDenied
            return
        }

        val recorder = Pcm16AudioRecorder(appContext)
        val vad = EnergyVad(sampleRateHz = recorder.config.sampleRateHz).apply {
            this.silenceThresholdDbfs = silenceThresholdDbfs
            this.silenceDurationMs = silenceDurationMs
            reset()
        }

        recordJob = scope.launch {
            val stream = ByteArrayOutputStream(64 * 1024)
            var stoppedByVad = false
            var cancelled = false

            val frames = Channel<ByteArray>(capacity = Channel.UNLIMITED)

            val ioJob = launch(Dispatchers.IO) {
                try {
                    recorder.start onAudio@{ buffer, bytesRead ->
                        // Copy because AudioRecord reuses the read buffer.
                        val copy = buffer.copyOfRange(0, bytesRead)

                        // Non-blocking send; dropping frames is preferable to blocking AudioRecord.
                        frames.trySend(copy)

                        // Always keep pulling audio; coroutine cancellation/stop will drain+close.
                        true
                    }
                } catch (_: CancellationException) {
                    // Stopping.
                } catch (t: Throwable) {
                    Log.e(tag, "Recording loop crashed", t)
                    frames.close(t)
                } finally {
                    frames.close()
                }
            }

            try {
                for (frame in frames) {
                    stream.write(frame)

                    val r = vad.process(frame, frame.size)

                    // Emit meter/VAD values for waveform rendering.
                    _audioLevelEvents.tryEmit(
                        AudioLevelEvent(
                            levelDbfs = r.levelDbfs,
                            vadActive = r.isSpeech,
                            elapsedMs = r.elapsedMs,
                            silenceMs = r.silenceMs,
                            timestamp = SystemClock.elapsedRealtimeNanos(),
                        ),
                    )

                    _state.value = State.Recording(
                        levelDbfs = r.levelDbfs,
                        elapsedMs = r.elapsedMs,
                        silenceMs = r.silenceMs,
                    )

                    if (r.shouldStop) {
                        stoppedByVad = true
                        // Stop consuming further audio; we'll stop/close in finally.
                        break
                    }

                    ensureActive()
                }
            } catch (_: CancellationException) {
                // User-initiated stop or focus-loss cancellation.
                cancelled = true
                Log.d(tag, "Recording cancelled")
            } catch (t: Throwable) {
                Log.e(tag, "Recording failed", t)
                _state.value = State.Error("Recording failed", t)
                return@launch
            } finally {
                // Ensure the producer stops and the channel is closed.
                frames.close()

                try {
                    recorder.stop()
                } catch (e: Exception) {
                    Log.w(tag, "recorder.stop failed", e)
                }

                try {
                    ioJob.cancelAndJoin()
                } catch (_: CancellationException) {
                }

                focusController.abandonFocus()
            }

            _state.value = State.Stopping

            val bytes = stream.toByteArray()
            lastPcm = bytes

            val file = if (saveToFileForTesting && bytes.isNotEmpty()) {
                try {
                    savePcmToCache(bytes)
                } catch (t: Throwable) {
                    Log.w(tag, "Failed to save PCM", t)
                    null
                }
            } else {
                null
            }

            if (bytes.isNotEmpty()) {
                _state.value = State.Completed(
                    pcm16Le = bytes,
                    sampleRateHz = recorder.config.sampleRateHz,
                    channels = 1,
                    encoding = recorder.config.encoding,
                    savedFile = file,
                    stoppedByVad = if (cancelled) false else stoppedByVad,
                )
            } else {
                _state.value = State.Idle
            }

            recordJob = null
        }
    }

    fun stop() {
        val job = recordJob
        if (job != null && job.isActive) {
            _state.value = State.Stopping
            job.cancel()
        } else {
            _state.value = State.Idle
        }
    }

    fun saveLastRecordingToCache(): File? {
        val bytes = lastPcm ?: return null
        return savePcmToCache(bytes)
    }

    private fun savePcmToCache(pcm: ByteArray): File {
        validatePcm16(pcm)
        val outDir = File(appContext.cacheDir, "recordings").apply { mkdirs() }
        val file = File(outDir, "mic_${System.currentTimeMillis()}_${AudioConstants.SAMPLE_RATE_HZ}hz_mono_s16le.pcm")
        file.outputStream().use { it.write(pcm) }
        Log.d(tag, "Saved recording: ${file.absolutePath} (${pcm.size} bytes)")
        return file
    }

    private fun validatePcm16(pcm: ByteArray) {
        require(pcm.isNotEmpty()) { "PCM buffer is empty" }
        require(pcm.size % 2 == 0) { "PCM16 must be an even number of bytes" }
    }
}
