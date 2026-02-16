package com.jackassistant.app.audio

import android.content.Context
import android.media.AudioAttributes as FrameworkAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.AudioAttributes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DefaultDataSource
import com.jackassistant.app.audio.pipe.PipeDataSourceFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

class AudioPlaybackManager(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val tag: String = "AudioPlaybackManager",
) : Closeable {

    companion object {
        private const val TTS_CACHE_MAX_FILES = 80
        private const val TTS_CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
    }

    sealed class State {
        data object Idle : State()
        data object Buffering : State()

        data class Playing(
            val positionMs: Long,
            val durationMs: Long?,
            val route: OutputRoute,
        ) : State()

        data class Paused(
            val positionMs: Long,
            val durationMs: Long?,
            val route: OutputRoute,
        ) : State()

        data object Completed : State()
        data object AudioFocusDenied : State()
        data class Error(val message: String, val throwable: Throwable? = null) : State()
    }

    enum class OutputRouteType {
        Bluetooth,
        Wired,
        Speaker,
        Earpiece,
        Unknown,
    }

    data class OutputRoute(
        val type: OutputRouteType,
        val deviceName: String? = null,
    )

    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _route = MutableStateFlow(currentOutputRoute())
    val route: StateFlow<OutputRoute> = _route.asStateFlow()

    private var focusRequest: AudioFocusRequest? = null
    private var pausedByFocusLoss: Boolean = false

    // Temp cache file created by play*Bytes(); deleted on end/stop/error.
    private var tempAudioToDelete: File? = null

    // Queueing state for gapless playback.
    private var queueActive: Boolean = false
    private var queueItemCount: Int = 0

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                Log.d(tag, "AUDIOFOCUS_LOSS")
                pausedByFocusLoss = false
                stop()
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                Log.d(tag, "AUDIOFOCUS_LOSS_TRANSIENT")
                if (player.isPlaying) {
                    pausedByFocusLoss = true
                    pause()
                }
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                Log.d(tag, "AUDIOFOCUS_GAIN")
                if (pausedByFocusLoss) {
                    pausedByFocusLoss = false
                    resume()
                }
            }
        }
    }

    private val baseDataSourceFactory = DefaultDataSource.Factory(appContext)
    private val dataSourceFactory = PipeDataSourceFactory(baseDataSourceFactory)

    private val player: ExoPlayer = ExoPlayer.Builder(appContext)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(appContext)
                .setDataSourceFactory(dataSourceFactory)
        )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build(),
            /* handleAudioFocus= */ false, // we manage focus ourselves
        )
        .build()

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>?) {
            _route.value = currentOutputRoute()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>?) {
            _route.value = currentOutputRoute()
        }
    }

    init {
        // Track device routing changes (Bluetooth / wired / speaker).
        try {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
        } catch (t: Throwable) {
            Log.w(tag, "Failed to register AudioDeviceCallback", t)
        }

        player.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_IDLE -> {
                            // No-op; stop() will set Idle explicitly.
                        }

                        Player.STATE_BUFFERING -> {
                            _state.value = State.Buffering
                        }

                        Player.STATE_READY -> {
                            // READY is covered by isPlaying changes.
                            if (!player.isPlaying) {
                                val (pos, dur) = posDur()
                                _state.value = State.Paused(pos, dur, route.value)
                            }
                        }

                        Player.STATE_ENDED -> {
                            queueActive = false
                            queueItemCount = 0
                            _state.value = State.Completed
                            abandonFocus()
                            cleanupTempAudio()
                        }
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    // Guard against overwriting Completed with Paused due to callback ordering.
                    if (!isPlaying) {
                        if (player.playbackState == Player.STATE_ENDED) return
                        if (player.playbackState == Player.STATE_IDLE) return
                    }

                    val (pos, dur) = posDur()
                    _state.value = if (isPlaying) {
                        State.Playing(pos, dur, route.value)
                    } else {
                        State.Paused(pos, dur, route.value)
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.e(tag, "Playback error", error)
                    queueActive = false
                    queueItemCount = 0
                    _state.value = State.Error("Playback failed: ${error.errorCodeName}", error)
                    abandonFocus()
                    cleanupTempAudio()
                }
            }
        )
    }

    /**
     * Plays an audio byte array by persisting it to cache and playing it via ExoPlayer.
     *
     * This avoids custom in-memory data sources and is robust across OS versions.
     */
    fun playAudioBytes(
        bytes: ByteArray,
        extension: String,
        fileNamePrefix: String = "tts_",
        autoPlay: Boolean = true,
    ): NetworklessPlayResult {
        if (bytes.isEmpty()) {
            val err = IllegalArgumentException("Audio buffer is empty")
            _state.value = State.Error(err.message ?: "Empty audio")
            return NetworklessPlayResult.Error(err)
        }

        val outDir = File(appContext.cacheDir, "tts")
        if (!outDir.exists() && !outDir.mkdirs()) {
            val t = IOException("Failed to create cache dir: ${outDir.absolutePath}")
            _state.value = State.Error("Cannot create cache directory", t)
            return NetworklessPlayResult.Error(t)
        }

        sweepTtsCacheDir(outDir)

        val safeExt = extension.trim().removePrefix(".").ifEmpty { "bin" }
        val file = File(outDir, "${fileNamePrefix}${System.currentTimeMillis()}.$safeExt")

        return try {
            cleanupTempAudio()
            file.outputStream().use { it.write(bytes) }
            tempAudioToDelete = file
            playFromFile(file, autoPlay = autoPlay)
            NetworklessPlayResult.Success(file)
        } catch (t: Throwable) {
            _state.value = State.Error("Failed to write audio to cache", t)
            cleanupTempAudio()
            NetworklessPlayResult.Error(t)
        }
    }

    fun playMp3Bytes(
        mp3: ByteArray,
        fileNamePrefix: String = "tts_",
        autoPlay: Boolean = true,
    ): NetworklessPlayResult = playAudioBytes(
        bytes = mp3,
        extension = "mp3",
        fileNamePrefix = fileNamePrefix,
        autoPlay = autoPlay,
    )

    fun playOpusBytes(
        opus: ByteArray,
        fileNamePrefix: String = "tts_",
        autoPlay: Boolean = true,
    ): NetworklessPlayResult = playAudioBytes(
        bytes = opus,
        extension = "opus",
        fileNamePrefix = fileNamePrefix,
        autoPlay = autoPlay,
    )

    fun playFromFile(file: File, autoPlay: Boolean = true) {
        if (!file.exists() || !file.canRead()) {
            val t = FileNotFoundException("File not found or unreadable: ${file.absolutePath}")
            _state.value = State.Error("Audio file not found", t)
            cleanupTempAudio()
            return
        }
        playUri(android.net.Uri.fromFile(file), autoPlay)
    }

    fun playUri(uri: android.net.Uri, autoPlay: Boolean = true) {
        queueClearAndPlay(MediaItem.fromUri(uri), autoPlay = autoPlay)
    }

    /**
     * Begins a new queue for gapless playback.
     *
     * Call once before the first [enqueue].
     */
    fun beginQueue(
        mimeType: String? = null,
        autoPlay: Boolean = true,
    ) {
        // mimeType currently unused (ExoPlayer infers from MediaItem); kept for dispatch API parity.
        if (!requestFocus()) {
            _state.value = State.AudioFocusDenied
            queueActive = false
            queueItemCount = 0
            return
        }

        _route.value = currentOutputRoute()

        try {
            cleanupTempAudio()
            player.stop()
            player.clearMediaItems()

            queueActive = true
            queueItemCount = 0

            // Ensure callers don't accidentally observe stale Completed.
            _state.value = State.Idle

            player.playWhenReady = autoPlay
        } catch (t: Throwable) {
            Log.e(tag, "beginQueue failed", t)
            _state.value = State.Error("Failed to begin playback queue", t)
            queueActive = false
            queueItemCount = 0
            abandonFocus()
        }
    }

    /** Enqueues [mediaItem] to the current playlist (gapless). */
    fun enqueue(
        mediaItem: MediaItem,
        autoPlayIfRestarted: Boolean = true,
    ) {
        try {
            if (!queueActive) {
                // Best-effort: allow callers to just enqueue without explicitly beginning a queue.
                beginQueue(autoPlay = true)
            }

            if (queueItemCount == 0) {
                player.setMediaItem(mediaItem)
                player.prepare()
            } else {
                player.addMediaItem(mediaItem)

                // If we reached ENDED before the next item was queued, try to restart.
                if (player.playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_IDLE) {
                    if (!requestFocus()) {
                        _state.value = State.AudioFocusDenied
                        return
                    }
                    _route.value = currentOutputRoute()
                    player.prepare()
                    if (autoPlayIfRestarted) player.playWhenReady = true
                }
            }

            queueItemCount++
        } catch (t: Throwable) {
            Log.e(tag, "enqueue failed", t)
            _state.value = State.Error("Failed to enqueue playback", t)
            abandonFocus()
        }
    }

    // Back-compat wrappers (older call sites).

    /** Clears the current playlist and starts playing [mediaItem]. */
    fun queueClearAndPlay(mediaItem: MediaItem, autoPlay: Boolean = true) {
        beginQueue(autoPlay = autoPlay)
        enqueue(mediaItem)
    }

    /** Adds [mediaItem] to the end of the current playlist (gapless). */
    fun queueAdd(mediaItem: MediaItem, autoPlayIfRestarted: Boolean = true) {
        enqueue(mediaItem, autoPlayIfRestarted = autoPlayIfRestarted)
    }

    suspend fun awaitFirstPlaying() {
        val started = state
            .dropWhile {
                it !is State.Playing &&
                    it !is State.Error &&
                    it !is State.AudioFocusDenied
            }
            .first()

        when (started) {
            is State.Playing -> return
            is State.AudioFocusDenied -> throw IllegalStateException("Audio focus denied")
            is State.Error -> throw started.throwable ?: IllegalStateException(started.message)
            else -> return
        }
    }

    suspend fun awaitPlaylistEnded() {
        val terminal = state
            .dropWhile {
                it is State.Idle ||
                    it is State.Buffering ||
                    it is State.Playing ||
                    it is State.Paused
            }
            .first()

        when (terminal) {
            is State.Completed -> return
            is State.AudioFocusDenied -> throw IllegalStateException("Audio focus denied")
            is State.Error -> throw terminal.throwable ?: IllegalStateException(terminal.message)
            else -> return
        }
    }

    fun pause() {
        try {
            player.pause()
        } catch (t: Throwable) {
            Log.w(tag, "pause failed", t)
        }
    }

    fun resume() {
        try {
            if (player.playbackState == Player.STATE_ENDED) {
                player.seekTo(0)
            }
            player.play()
        } catch (t: Throwable) {
            Log.w(tag, "resume failed", t)
        }
    }

    fun stop() {
        try {
            player.stop()
            player.clearMediaItems()
        } catch (t: Throwable) {
            Log.w(tag, "stop failed", t)
        } finally {
            queueActive = false
            queueItemCount = 0
            abandonFocus()
            cleanupTempAudio()
            _state.value = State.Idle
        }
    }

    fun isPlaying(): Boolean = player.isPlaying

    override fun close() {
        try {
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        } catch (t: Throwable) {
            Log.w(tag, "Failed to unregister AudioDeviceCallback", t)
        }

        cleanupTempAudio()
        abandonFocus()

        try {
            player.release()
        } catch (t: Throwable) {
            Log.w(tag, "player.release failed", t)
        }
    }

    private fun requestFocus(): Boolean {
        val attrs = FrameworkAudioAttributes.Builder()
            .setUsage(FrameworkAudioAttributes.USAGE_MEDIA)
            .setContentType(FrameworkAudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val result = if (Build.VERSION.SDK_INT >= 26) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(focusListener)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(true)
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            )
        }

        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        Log.d(tag, "requestFocus granted=$granted")
        return granted
    }

    private fun abandonFocus() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                focusRequest = null
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(focusListener)
            }
        } catch (t: Throwable) {
            Log.w(tag, "abandonFocus failed", t)
        }
    }

    private fun cleanupTempAudio() {
        val f = tempAudioToDelete
        tempAudioToDelete = null
        if (f == null) return

        try {
            if (f.exists()) {
                val deleted = f.delete()
                Log.d(tag, "Deleted temp audio: ${f.name} deleted=$deleted")
            }
        } catch (e: Exception) {
            Log.w(tag, "Failed to delete temp audio: ${f.absolutePath}", e)
        }
    }

    private fun sweepTtsCacheDir(dir: File) {
        try {
            val files = dir.listFiles()?.filter { it.isFile }.orEmpty()
            if (files.isEmpty()) return

            val now = System.currentTimeMillis()

            files.forEach { file ->
                if ((now - file.lastModified()) > TTS_CACHE_MAX_AGE_MS) {
                    try {
                        file.delete()
                    } catch (_: Throwable) {
                    }
                }
            }

            val remaining = dir.listFiles()?.filter { it.isFile }.orEmpty()
                .sortedByDescending { it.lastModified() }

            if (remaining.size > TTS_CACHE_MAX_FILES) {
                remaining.drop(TTS_CACHE_MAX_FILES).forEach { stale ->
                    try {
                        stale.delete()
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(tag, "Failed to sweep TTS cache directory", t)
        }
    }

    private fun posDur(): Pair<Long, Long?> {
        val pos = try {
            player.currentPosition
        } catch (_: Throwable) {
            0L
        }

        val dur = try {
            val d = player.duration
            if (d == C.TIME_UNSET) null else d
        } catch (_: Throwable) {
            null
        }

        return pos to dur
    }

    private fun currentOutputRoute(): OutputRoute {
        return try {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

            // Prefer reporting Bluetooth over wired over speaker.
            val bt = devices.firstOrNull {
                when (it.type) {
                    android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
                    android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
                    else -> false
                }
            }
            if (bt != null) return OutputRoute(OutputRouteType.Bluetooth, bt.productName?.toString())

            val wired = devices.firstOrNull {
                when (it.type) {
                    android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
                    android.media.AudioDeviceInfo.TYPE_USB_DEVICE -> true
                    else -> false
                }
            }
            if (wired != null) return OutputRoute(OutputRouteType.Wired, wired.productName?.toString())

            // If none detected, assume speaker.
            OutputRoute(OutputRouteType.Speaker)
        } catch (t: Throwable) {
            Log.w(tag, "Failed to determine output route", t)
            OutputRoute(OutputRouteType.Unknown)
        }
    }

    sealed class NetworklessPlayResult {
        data class Success(val file: File) : NetworklessPlayResult()
        data class Error(val throwable: Throwable) : NetworklessPlayResult()
    }
}
