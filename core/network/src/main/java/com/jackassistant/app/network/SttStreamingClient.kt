package com.jackassistant.app.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.jackassistant.app.audio.AudioFocusController
import com.jackassistant.app.audio.AudioLevelEvent
import com.jackassistant.app.audio.EnergyVad
import com.jackassistant.app.audio.Pcm16AudioRecorder
import com.jackassistant.app.audio.SttAudioFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Microphone capture → ConnectionManager STT streaming bridge.
 *
 * Captures 16kHz PCM16LE mono mic audio and feeds the [ConnectionManager] with
 * exact 20ms frames (320 samples = 640 bytes) via [ConnectionManager.sendPcm16kFrame].
 *
 * Notes:
 * - [Pcm16AudioRecorder] may deliver variable chunk sizes; this client rechunks into 640B frames.
 * - Audio focus is requested; any focus loss triggers [stop].
 * - If [ConnectionManager.sendPcm16kFrame] returns false (disconnected), frames are dropped.
 * - Emits [audioLevelEvents] at 20ms cadence for waveform UI.
 */
class SttStreamingClient(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val connectionManager: ConnectionManager,
    private val tag: String = "SttStreamingClient",
) {

    val partialDeltas = connectionManager.sttPartialDeltas
    val finalTranscripts = connectionManager.sttFinalTranscripts

    private val _audioLevelEvents = MutableSharedFlow<AudioLevelEvent>(
        replay = 0,
        extraBufferCapacity = 256,
    )
    val audioLevelEvents: Flow<AudioLevelEvent> = _audioLevelEvents.asSharedFlow()

    private var recordJob: Job? = null
    private var focusController: AudioFocusController? = null

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    /**
     * Start mic capture. Returns false if permission is missing, focus is denied, or already running.
     */
    fun start(): Boolean {
        if (!hasRecordAudioPermission()) {
            Log.w(tag, "RECORD_AUDIO permission not granted")
            return false
        }

        if (recordJob?.isActive == true) return false

        val fc = AudioFocusController(appContext, onFocusLost = { _ ->
            // Stop immediately on any focus loss (calls, media interruptions).
            stop()
        })

        if (!fc.requestFocus()) {
            fc.abandonFocus()
            Log.w(tag, "Audio focus denied")
            return false
        }

        focusController = fc

        // Best-effort: ensure the WS is connecting/connected.
        connectionManager.connectOpenAiRealtimeIfPossible()

        val recorder = Pcm16AudioRecorder(appContext)

        // Producer/consumer to avoid blocking AudioRecord read loop.
        // Keep capacity small to prefer fresh audio over buffered stale audio (lower latency).
        val chunks = Channel<ByteArray>(capacity = 8)

        recordJob = scope.launch(Dispatchers.Default) {
            val vad = EnergyVad(sampleRateHz = SttAudioFormat.INPUT_SAMPLE_RATE_HZ)
            vad.reset()

            val ioJob = launch(Dispatchers.IO) {
                try {
                    recorder.start onAudio@{ buffer, bytesRead ->
                        // AudioRecord reuses the read buffer; copy before handing off.
                        val copy = buffer.copyOfRange(0, bytesRead)
                        val offered = chunks.trySend(copy)
                        if (offered.isFailure) {
                            // Drop if the consumer is behind; stale audio is worse than a small gap.
                        }
                        true
                    }
                } catch (_: CancellationException) {
                    // Normal stop.
                } catch (t: Throwable) {
                    Log.e(tag, "Recording loop crashed", t)
                    chunks.close(t)
                } finally {
                    chunks.close()
                }
            }

            try {
                val chunker = Pcm16FrameChunker(frameBytes = SttAudioFormat.INPUT_FRAME_BYTES)

                for (chunk in chunks) {
                    chunker.push(chunk)

                    while (true) {
                        val frame = chunker.popFrameOrNull() ?: break

                        // Emit level event for UI.
                        try {
                            val r = vad.process(frame, frame.size)
                            _audioLevelEvents.tryEmit(
                                AudioLevelEvent(
                                    levelDbfs = r.levelDbfs,
                                    vadActive = r.isSpeech,
                                    elapsedMs = r.elapsedMs,
                                    silenceMs = r.silenceMs,
                                    timestamp = SystemClock.elapsedRealtimeNanos(),
                                ),
                            )
                        } catch (_: Throwable) {
                            // Non-fatal.
                        }

                        val ok = connectionManager.sendPcm16kFrame(frame)
                        if (!ok) {
                            // Disconnected: drop frames to avoid backpressure.
                            // (We keep capturing; the connection may recover.)
                        }
                    }

                    ensureActive()
                }
            } catch (_: CancellationException) {
                // stopping
            } finally {
                chunks.close()

                try {
                    recorder.stop()
                } catch (_: Throwable) {
                }

                try {
                    ioJob.cancelAndJoin()
                } catch (_: CancellationException) {
                }

                try {
                    fc.abandonFocus()
                } catch (_: Throwable) {
                }

                if (focusController === fc) {
                    focusController = null
                }
            }
        }

        return true
    }

    fun stop() {
        val job = recordJob
        if (job != null && job.isActive) {
            job.cancel()
        }
        recordJob = null

        try {
            focusController?.abandonFocus()
        } catch (_: Throwable) {
        } finally {
            focusController = null
        }
    }

    fun updateEndpointingSilenceMs(silenceDurationMs: Long): Boolean {
        return connectionManager.updateOpenAiEndpointingSilenceMs(silenceDurationMs)
    }

    /**
     * Rechunker that converts arbitrary PCM byte chunks into fixed-size frames.
     */
    internal class Pcm16FrameChunker(
        private val frameBytes: Int,
    ) {
        private var buf = ByteArray(frameBytes * 4)
        private var len: Int = 0

        fun reset() {
            len = 0
        }

        fun push(bytes: ByteArray) {
            if (bytes.isEmpty()) return

            ensureCapacity(len + bytes.size)
            System.arraycopy(bytes, 0, buf, len, bytes.size)
            len += bytes.size
        }

        fun popFrameOrNull(): ByteArray? {
            if (len < frameBytes) return null

            val out = buf.copyOfRange(0, frameBytes)
            // shift left
            System.arraycopy(buf, frameBytes, buf, 0, len - frameBytes)
            len -= frameBytes
            return out
        }

        private fun ensureCapacity(needed: Int) {
            if (buf.size >= needed) return
            val newSize = maxOf(needed, maxOf(frameBytes * 4, buf.size * 2))
            buf = buf.copyOf(newSize)
        }
    }
}
