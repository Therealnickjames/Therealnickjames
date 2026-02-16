package com.jackassistant.app.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AudioRecord wrapper for 16kHz, mono, PCM 16-bit.
 *
 * Provides efficient buffer sizing, optional Bluetooth mic preference, and strict lifecycle handling.
 */
class Pcm16AudioRecorder(
    private val appContext: Context,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val audioSource: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION,
    private val tag: String = "Pcm16AudioRecorder",
) {

    data class Config(
        val sampleRateHz: Int = AudioConstants.SAMPLE_RATE_HZ,
        val channelMask: Int = AudioFormat.CHANNEL_IN_MONO,
        val encoding: Int = AudioFormat.ENCODING_PCM_16BIT,
        val targetReadChunkMs: Int = AudioConstants.TARGET_READ_CHUNK_MS,
    )

    private var audioRecord: AudioRecord? = null
    private var acousticEchoCanceler: AcousticEchoCanceler? = null
    private val isRunning = AtomicBoolean(false)

    val config: Config = Config()

    fun isRecording(): Boolean = isRunning.get()

    /**
     * Starts recording and invokes [onAudio] with fresh PCM bytes.
     *
     * Callers should stop by returning false from [onAudio] or by calling [stop].
     */
    suspend fun start(onAudio: (buffer: ByteArray, bytesRead: Int) -> Boolean) {
        withContext(dispatcher) {
            if (!isRunning.compareAndSet(false, true)) return@withContext

            try {
                val record = buildAudioRecord()
                audioRecord = record

                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("AudioRecord failed to initialize (state=${record.state})")
                }

                preferBluetoothMicIfAvailable(record)
                enableAcousticEchoCancelerIfAvailable(record)

                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IllegalStateException("AudioRecord failed to start (recordingState=${record.recordingState})")
                }

                val bytesPerSample = 2
                val chunkSamples = (config.sampleRateHz * config.targetReadChunkMs) / 1000
                val chunkBytes = chunkSamples * bytesPerSample

                // Use a buffer at least as large as minBufferSize.
                val minBytes = AudioRecord.getMinBufferSize(config.sampleRateHz, config.channelMask, config.encoding)
                val readBuffer = ByteArray(maxOf(chunkBytes, minBytes))

                while (isRunning.get()) {
                    val n = record.read(readBuffer, 0, readBuffer.size)
                    if (n <= 0) {
                        // AudioRecord returns error codes as negative ints.
                        if (n == AudioRecord.ERROR_INVALID_OPERATION || n == AudioRecord.ERROR_BAD_VALUE) {
                            throw IllegalStateException("AudioRecord.read() error=$n")
                        }
                        continue
                    }

                    val shouldContinue = onAudio(readBuffer, n)
                    if (!shouldContinue) break
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(tag, "Recording loop crashed", t)
                throw t
            } finally {
                stopInternal()
            }
        }
    }

    fun stop() {
        isRunning.set(false)
        stopInternal()
    }

    private fun stopInternal() {
        val record = audioRecord
        audioRecord = null

        try {
            try {
                acousticEchoCanceler?.release()
            } catch (_: Throwable) {
            }
            acousticEchoCanceler = null

            record?.let {
                try {
                    if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        it.stop()
                    }
                } catch (_: Throwable) {
                    // ignore
                }

                try {
                    it.release()
                } catch (_: Throwable) {
                    // ignore
                }
            }
        } finally {
            isRunning.set(false)
        }
    }

    private fun enableAcousticEchoCancelerIfAvailable(record: AudioRecord) {
        try {
            if (!AcousticEchoCanceler.isAvailable()) return
            val sessionId = record.audioSessionId
            if (sessionId <= 0) return

            acousticEchoCanceler = AcousticEchoCanceler.create(sessionId)?.apply {
                enabled = true
            }
            Log.d(tag, "AcousticEchoCanceler attached sessionId=$sessionId enabled=${acousticEchoCanceler?.enabled == true}")
        } catch (t: Throwable) {
            Log.w(tag, "Failed to attach AcousticEchoCanceler", t)
        }
    }

    private fun buildAudioRecord(): AudioRecord {
        val format = AudioFormat.Builder()
            .setSampleRate(config.sampleRateHz)
            .setEncoding(config.encoding)
            .setChannelMask(config.channelMask)
            .build()

        val minBytes = AudioRecord.getMinBufferSize(config.sampleRateHz, config.channelMask, config.encoding)
        val bufferBytes = maxOf(minBytes, (config.sampleRateHz * 2 /*bytes*/ * 200) / 1000) // ~200ms

        return AudioRecord.Builder()
            .setAudioSource(audioSource)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferBytes)
            .build()
    }

    private fun preferBluetoothMicIfAvailable(record: AudioRecord) {
        // Best-effort: prefer BT headset mic if present.
        // This is optional; system will still route to default mic if none.
        try {
            if (Build.VERSION.SDK_INT < 23) return

            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            val devices = if (Build.VERSION.SDK_INT >= 31) {
                audioManager.availableCommunicationDevices
            } else {
                @Suppress("DEPRECATION")
                audioManager.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS).toList()
            }

            val bt = devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }

            if (bt != null) {
                val ok = record.setPreferredDevice(bt)
                Log.d(tag, "Preferred BT device set=$ok type=${bt.type}")
            }
        } catch (t: Throwable) {
            Log.w(tag, "Bluetooth preferred device selection failed", t)
        }
    }
}
