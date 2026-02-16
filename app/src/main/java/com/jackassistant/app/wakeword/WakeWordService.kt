package com.jackassistant.app.wakeword

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.jackassistant.app.MainActivity
import com.jackassistant.app.R
import com.jackassistant.app.service.JackStreamingService
import kotlinx.coroutines.*

/**
 * Foreground service for wake word detection using openWakeWord ONNX models.
 *
 * Audio: 16kHz mono PCM16
 * Chunking: 80ms (1280 samples)
 * Pipeline: PCM -> melspectrogram.onnx -> embedding_model.onnx -> wake word model -> probability
 */
class WakeWordService : Service() {

    private enum class RouteType {
        Bluetooth,
        Wired,
        Speaker,
        Unknown,
    }

    private data class WakeRouteProfile(
        val thresholdDelta: Float,
        val consecutiveHotFrames: Int,
        val refractoryOffsetMs: Long,
    )

    companion object {
        private const val TAG = "WakeWordService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "wake_word_channel"

        // Audio configuration
        private const val SAMPLE_RATE = 16000
        private const val CHANNELS = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val CHUNK_SAMPLES = 1280 // 80ms at 16kHz

        // Trigger logic
        private const val WAKEWORD_PAUSE_AFTER_TRIGGER_MS = 62_000L

        private val ROUTE_PROFILE_SPEAKER = WakeRouteProfile(
            thresholdDelta = 0.08f,
            consecutiveHotFrames = 3,
            refractoryOffsetMs = 800L,
        )

        private val ROUTE_PROFILE_HEADSET = WakeRouteProfile(
            thresholdDelta = 0.0f,
            consecutiveHotFrames = 2,
            refractoryOffsetMs = 0L,
        )

        private val ROUTE_PROFILE_UNKNOWN = WakeRouteProfile(
            thresholdDelta = 0.04f,
            consecutiveHotFrames = 2,
            refractoryOffsetMs = 300L,
        )

        fun startService(context: Context) {
            val intent = Intent(context, WakeWordService::class.java)
            context.startForegroundService(intent)
        }

        fun stopService(context: Context) {
            val intent = Intent(context, WakeWordService::class.java)
            context.stopService(intent)
        }
    }

    private var audioRecord: AudioRecord? = null
    private var isRunning = false
    private var detectionJob: Job? = null

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    // Wake word detection state
    private val probabilityBuffer = ArrayDeque<Float>()
    private var lastDetectionTime = 0L
    private var hotFrameStreak = 0

    private var detectionThreshold: Float = WakeWordCalibration.DEFAULT.threshold
    private var smoothingFrames: Int = WakeWordCalibration.DEFAULT.smoothingFrames
    private var refractoryBaseMs: Long = WakeWordCalibration.DEFAULT.refractoryMs
    private var wakeWordEngine: OnnxWakeWordEngine? = null
    private lateinit var audioManager: AudioManager
    private var lastRouteType: RouteType = RouteType.Unknown

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        reloadCalibrationConfig()

        wakeWordEngine = OnnxWakeWordEngine.create(this)
        Log.d(
            TAG,
            "WakeWordService created (onnx enabled=${wakeWordEngine?.isEnabled == true}, threshold=$detectionThreshold, smoothing=$smoothingFrames, refractoryMs=$refractoryBaseMs)",
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        reloadCalibrationConfig()
        Log.d(TAG, "WakeWordService starting")

        val notification = createNotification(text = "Listening for wake word...")
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        startWakeWordDetection()

        return START_STICKY
    }

    override fun onDestroy() {
        Log.d(TAG, "WakeWordService stopping")
        stopWakeWordDetection()

        try {
            wakeWordEngine?.close()
        } catch (_: Throwable) {
        }
        wakeWordEngine = null

        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.d(TAG, "Task removed; stopping wake word service")
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Wake Word Detection",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Listening for wake word"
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
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Jack Assistant")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun startWakeWordDetection() {
        if (isRunning) return

        if (wakeWordEngine?.isEnabled != true) {
            Log.w(TAG, "Wake word engine is disabled (missing models or init failure). Service will stay alive but not detect.")
            updateNotification("Wake word disabled (missing models)")
        } else {
            Log.i(TAG, "Starting ONNX wake word detection")
        }

        val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNELS, ENCODING)
        val adjustedBufferSize = maxOf(bufferSize, SAMPLE_RATE / 2)

        try {
            audioRecord = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(CHANNELS)
                        .setEncoding(ENCODING)
                        .build()
                )
                .setBufferSizeInBytes(adjustedBufferSize)
                .build()

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize")
                return
            }

            isRunning = true
            audioRecord?.startRecording()

            detectionJob = serviceScope.launch {
                processAudio()
            }

            Log.d(TAG, "Wake word detection started")
        } catch (e: SecurityException) {
            Log.e(TAG, "Missing microphone permission", e)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio recording", e)
        }
    }

    private fun stopWakeWordDetection() {
        isRunning = false
        detectionJob?.cancel()

        audioRecord?.apply {
            if (recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                stop()
            }
            release()
        }
        audioRecord = null

        Log.d(TAG, "Wake word detection stopped")
    }

    private suspend fun processAudio() = withContext(Dispatchers.Default) {
        val audioBuffer = ShortArray(CHUNK_SAMPLES)

        while (isRunning && audioRecord != null) {
            try {
                val samplesRead = audioRecord?.read(audioBuffer, 0, CHUNK_SAMPLES, AudioRecord.READ_BLOCKING) ?: 0
                if (samplesRead <= 0) {
                    delay(10)
                    continue
                }

                // Optional cheap gating: skip extremely silent frames.
                val rmsDb = calculateRMSdB(audioBuffer, samplesRead)
                if (rmsDb < -60f) {
                    continue
                }

                val engine = wakeWordEngine
                val probability = if (engine?.isEnabled == true) {
                    engine.predict(audioBuffer, samplesRead)
                } else {
                    0f
                }

                probabilityBuffer.addLast(probability)
                while (probabilityBuffer.size > smoothingFrames) probabilityBuffer.removeFirst()

                val smoothedProbability = probabilityBuffer.average().toFloat()
                val routeType = currentOutputRouteType()
                if (routeType != lastRouteType) {
                    lastRouteType = routeType
                    Log.d(TAG, "wakeword_route type=$routeType")
                }

                val routeProfile = profileForRoute(routeType)
                val adaptiveThreshold = (
                    detectionThreshold +
                        routeProfile.thresholdDelta +
                        noisyEnvironmentThresholdPenalty(rmsDb)
                    ).coerceAtMost(0.95f)
                val now = System.currentTimeMillis()

                val rawThreshold = (adaptiveThreshold * 0.85f).coerceIn(0f, 1f)
                val isHotFrame = smoothedProbability >= adaptiveThreshold && probability >= rawThreshold
                hotFrameStreak = if (isHotFrame) hotFrameStreak + 1 else 0

                val routeRefractoryMs = refractoryBaseMs + routeProfile.refractoryOffsetMs
                if (hotFrameStreak >= routeProfile.consecutiveHotFrames && now - lastDetectionTime > routeRefractoryMs) {
                    lastDetectionTime = now
                    hotFrameStreak = 0
                    onWakeWordDetected(smoothedProbability)
                }
            } catch (ce: CancellationException) {
                // Service stopping.
                return@withContext
            } catch (t: Throwable) {
                Log.e(TAG, "Error processing audio", t)
                delay(100)
            }
        }
    }

    private fun calculateRMSdB(frame: ShortArray, n: Int): Float {
        var sumSquares = 0.0
        val count = n.coerceAtMost(frame.size).coerceAtLeast(1)
        for (i in 0 until count) {
            val s = frame[i].toDouble()
            sumSquares += s * s
        }
        val meanSquares = sumSquares / count
        val rms = kotlin.math.sqrt(meanSquares)
        return if (rms > 0) 20 * kotlin.math.log10(rms / 32767.0).toFloat() else -80.0f
    }

    private fun onWakeWordDetected(probability: Float) {
        Log.i(TAG, "Wake word detected (p=$probability)")

        // Spotify-style: keep interaction in foreground service notifications; do not pop UI.
        val detectedAtNanos = SystemClock.elapsedRealtimeNanos()
        JackStreamingService.onWakeWordTriggered(this, probability, detectedAtNanos)
        updateNotification("Wake word detected • Jack listening")

        // Pause wake-word mic capture while a hands-free voice session runs in JackStreamingService.
        stopWakeWordDetection()

        // Also send a local broadcast for in-app listeners
        val broadcastIntent = Intent("com.jackassistant.WAKE_WORD_DETECTED").apply {
            putExtra("wake_word_probability", probability)
            setPackage(packageName)
        }
        sendBroadcast(broadcastIntent)

        serviceScope.launch {
            delay(WAKEWORD_PAUSE_AFTER_TRIGGER_MS)

            while (!isRunning && JackStreamingService.isInteractionActive()) {
                delay(3_000L)
            }

            if (!isRunning && !JackStreamingService.isInteractionActive()) {
                startWakeWordDetection()
            }

            updateNotification("Listening for wake word...")
        }
    }

    private fun noisyEnvironmentThresholdPenalty(rmsDb: Float): Float {
        return when {
            rmsDb >= -30f -> 0.15f
            rmsDb >= -36f -> 0.10f
            rmsDb >= -42f -> 0.06f
            else -> 0f
        }
    }

    private fun profileForRoute(routeType: RouteType): WakeRouteProfile {
        return when (routeType) {
            RouteType.Bluetooth,
            RouteType.Wired -> ROUTE_PROFILE_HEADSET

            RouteType.Speaker -> ROUTE_PROFILE_SPEAKER
            RouteType.Unknown -> ROUTE_PROFILE_UNKNOWN
        }
    }

    private fun currentOutputRouteType(): RouteType {
        return try {
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

            val hasBluetooth = devices.any {
                when (it.type) {
                    android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
                    android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
                    else -> false
                }
            }
            if (hasBluetooth) return RouteType.Bluetooth

            val hasWired = devices.any {
                when (it.type) {
                    android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
                    android.media.AudioDeviceInfo.TYPE_USB_DEVICE -> true
                    else -> false
                }
            }
            if (hasWired) return RouteType.Wired

            RouteType.Speaker
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to determine output route for wake profiles", t)
            RouteType.Unknown
        }
    }

    private fun reloadCalibrationConfig() {
        val prefs = WakeWordCalibration.prefs(this)
        val config = WakeWordCalibration.load(prefs)

        detectionThreshold = config.threshold
        smoothingFrames = config.smoothingFrames
        refractoryBaseMs = config.refractoryMs

        probabilityBuffer.clear()
        hotFrameStreak = 0

        Log.d(
            TAG,
            "wakeword_calibration profile=${config.profile} threshold=$detectionThreshold smoothing=$smoothingFrames refractoryMs=$refractoryBaseMs",
        )
    }

    private fun updateNotification(text: String) {
        val notification = createNotification(text)
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, notification)
    }
}
