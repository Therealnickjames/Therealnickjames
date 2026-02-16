package com.jackassistant.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.jackassistant.app.MainActivity
import com.jackassistant.app.R
import com.jackassistant.app.audio.AudioFocusController
import com.jackassistant.app.data.repository.MarkdownNoteStore
import com.jackassistant.app.data.repository.NoteRepository
import com.jackassistant.app.network.ConnectionManager
import com.jackassistant.app.security.KeystoreManager
import com.jackassistant.app.voice.LatencyTelemetry
import com.jackassistant.app.voice.VoiceInteractionManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Week-1 foundation service:
 * - Holds a PARTIAL_WAKE_LOCK to keep CPU active for background audio/network.
 * - Keeps the ConnectionManager alive (HTTP pool + OpenAI WS).
 * - Establishes a voice-communication audio session baseline.
 */
@AndroidEntryPoint
class JackStreamingService : Service() {

    companion object {
        private const val TAG = "JackStreamingService"

        private const val CHANNEL_ID = "jack_streaming_channel"
        private const val NOTIFICATION_ID = 1101

        private const val ACTION_START = "com.jackassistant.app.service.action.START_STREAMING"
        private const val ACTION_STOP = "com.jackassistant.app.service.action.STOP_STREAMING"
        private const val ACTION_WAKE_WORD_TRIGGERED = "com.jackassistant.app.service.action.WAKE_WORD_TRIGGERED"

        private const val EXTRA_WAKE_PROBABILITY = "extra_wake_probability"
        private const val EXTRA_WAKE_DETECTED_NANOS = "extra_wake_detected_nanos"
        private const val VOICE_SESSION_WINDOW_MS = 60_000L
        private const val VOICE_SESSION_RECHECK_MS = 15_000L

        @Volatile
        private var interactionActive: Boolean = false

        fun isInteractionActive(): Boolean = interactionActive

        fun start(context: Context) {
            val intent = Intent(context, JackStreamingService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, JackStreamingService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun onWakeWordTriggered(
            context: Context,
            probability: Float,
            detectedAtNanos: Long = SystemClock.elapsedRealtimeNanos(),
        ) {
            val intent = Intent(context, JackStreamingService::class.java).apply {
                action = ACTION_WAKE_WORD_TRIGGERED
                putExtra(EXTRA_WAKE_PROBABILITY, probability)
                putExtra(EXTRA_WAKE_DETECTED_NANOS, detectedAtNanos)
            }
            context.startForegroundService(intent)
        }
    }

    @Inject lateinit var connectionManager: ConnectionManager
    @Inject lateinit var keystoreManager: KeystoreManager
    @Inject lateinit var noteRepository: NoteRepository
    @Inject lateinit var markdownNoteStore: MarkdownNoteStore

    private var wakeLock: PowerManager.WakeLock? = null
    private var audioFocus: AudioFocusController? = null
    private var prevAudioMode: Int? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var voiceManager: VoiceInteractionManager? = null
    private var voiceSessionJob: Job? = null
    private var voiceStateJob: Job? = null
    private var pendingWakeDetectedNanos: Long = 0L
    private var awaitingWakeToListeningMetric: Boolean = false
    private var lastNonListeningStateAtMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Log.d(TAG, "Stopping")
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_WAKE_WORD_TRIGGERED -> {
                val probability = intent.getFloatExtra(EXTRA_WAKE_PROBABILITY, -1f)
                pendingWakeDetectedNanos = intent.getLongExtra(EXTRA_WAKE_DETECTED_NANOS, 0L)
                Log.d(TAG, "Wake-triggered session start (p=$probability)")
                ensureRuntimeStarted()
                startVoiceSession()
                return START_STICKY
            }

            ACTION_START, null -> {
                Log.d(TAG, "Starting")
                ensureRuntimeStarted()

                return START_STICKY
            }

            else -> {
                Log.d(TAG, "Unknown action=${intent.action}")
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy")
        stopVoiceSession()

        try {
            voiceSessionJob?.cancel()
        } catch (_: Throwable) {
        }
        voiceSessionJob = null

        try {
            voiceStateJob?.cancel()
        } catch (_: Throwable) {
        }
        voiceStateJob = null

        try {
            voiceManager?.stop()
        } catch (_: Throwable) {
        }
        voiceManager = null

        try {
            serviceScope.cancel()
        } catch (_: Throwable) {
        }

        try {
            wakeLock?.release()
        } catch (_: Throwable) {
        }
        wakeLock = null

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.d(TAG, "Task removed; stopping service")
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun startInForeground() {
        val notification = createNotification("Ready for wake word")

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureRuntimeStarted() {
        startInForeground()
        acquireWakeLock()

        connectionManager.prewarm()

        if (voiceManager == null) {
            voiceManager = VoiceInteractionManager(
                appContext = applicationContext,
                scope = serviceScope,
                connectionManager = connectionManager,
                keystoreManager = keystoreManager,
                noteRepository = noteRepository,
                markdownNoteStore = markdownNoteStore,
            )

            voiceStateJob = serviceScope.launch {
                voiceManager?.state?.collect { s ->
                    when (s) {
                        is VoiceInteractionManager.State.Thinking,
                        is VoiceInteractionManager.State.Speaking,
                        is VoiceInteractionManager.State.Error,
                        VoiceInteractionManager.State.Idle -> {
                            lastNonListeningStateAtMs = SystemClock.elapsedRealtime()
                        }

                        is VoiceInteractionManager.State.Listening -> Unit
                    }

                    if (s is VoiceInteractionManager.State.Listening && awaitingWakeToListeningMetric) {
                        val detectedNanos = pendingWakeDetectedNanos
                        if (detectedNanos > 0L) {
                            val deltaMs = (SystemClock.elapsedRealtimeNanos() - detectedNanos) / 1_000_000L
                            LatencyTelemetry.record("wake_to_listening_ms", deltaMs)
                        }
                        awaitingWakeToListeningMetric = false
                        pendingWakeDetectedNanos = 0L
                    }

                    val text = when (s) {
                        VoiceInteractionManager.State.Idle -> "Ready for wake word"
                        is VoiceInteractionManager.State.Listening -> "Jack listening"
                        is VoiceInteractionManager.State.Thinking -> "Jack thinking"
                        is VoiceInteractionManager.State.Speaking -> "Jack speaking"
                        is VoiceInteractionManager.State.Error -> "Voice error: ${s.message}"
                    }
                    updateForegroundNotification(text)
                }
            }
        }
    }

    private fun startVoiceSession() {
        configureInteractionAudioSession()

        awaitingWakeToListeningMetric = pendingWakeDetectedNanos > 0L
        interactionActive = true
        lastNonListeningStateAtMs = SystemClock.elapsedRealtime()

        val manager = voiceManager ?: return
        manager.startVoiceLoop(activity = null)
        updateForegroundNotification("Jack listening")

        try {
            voiceSessionJob?.cancel()
        } catch (_: Throwable) {
        }

        voiceSessionJob = serviceScope.launch {
            while (true) {
                delay(VOICE_SESSION_RECHECK_MS)

                val currentState = voiceManager?.state?.value ?: break
                val now = SystemClock.elapsedRealtime()
                val elapsedSinceNonListening = now - lastNonListeningStateAtMs

                val shouldStop =
                    currentState is VoiceInteractionManager.State.Listening &&
                        elapsedSinceNonListening >= VOICE_SESSION_WINDOW_MS

                if (shouldStop) {
                    stopVoiceSession()
                    break
                }
            }
        }
    }

    private fun stopVoiceSession() {
        interactionActive = false

        try {
            voiceManager?.stop()
        } catch (_: Throwable) {
        }

        releaseInteractionAudioSession()
        updateForegroundNotification("Ready for wake word")
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "JackAssistant:StreamingService",
        ).apply {
            setReferenceCounted(false)
            // No timeout: we release onDestroy.
            acquire()
        }
        Log.d(TAG, "WakeLock acquired")
    }

    private fun configureInteractionAudioSession() {
        if (audioFocus != null) return

        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        prevAudioMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION

        audioFocus = AudioFocusController(
            context = applicationContext,
            tag = TAG,
            onFocusLost = { transient ->
                Log.d(TAG, "Audio focus lost transient=$transient")
                // Foundation only: we don't stop automatically.
            },
        )

        audioFocus?.requestFocus()
    }

    private fun releaseInteractionAudioSession() {
        try {
            audioFocus?.abandonFocus()
        } catch (_: Throwable) {
        }
        audioFocus = null

        try {
            prevAudioMode?.let { mode ->
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.mode = mode
            }
        } catch (_: Throwable) {
        }
        prevAudioMode = null
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Jack Streaming",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps Jack's streaming connections and audio session alive"
            setSound(null, null)
        }

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(channel)
    }

    private fun createNotification(text: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Jack Assistant")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentIntent(pendingIntent)
            .addAction(
                R.drawable.ic_mic,
                "Stop Jack",
                PendingIntent.getService(
                    this,
                    1,
                    Intent(this, JackStreamingService::class.java).apply { action = ACTION_STOP },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun updateForegroundNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, createNotification(text))
    }
}
