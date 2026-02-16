package com.jackassistant.app.wakeword

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object WakeCalibrationWizard {
    data class Result(
        val samples: List<Float>,
        val suggestedThreshold: Float,
    )

    suspend fun collectSamples(
        context: Context,
        targetSamples: Int = 5,
        timeoutMs: Long = 45_000L,
    ): Result = withContext(Dispatchers.Default) {
        val engine = OnnxWakeWordEngine.create(context)
        if (!engine.isEnabled) {
            throw IllegalStateException("Wake word engine is not available")
        }

        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val record = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuffer, CHUNK_SAMPLES * 2))
            .build()

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            throw IllegalStateException("Calibration microphone failed to initialize")
        }

        val samples = ArrayList<Float>(targetSamples)
        val frame = ShortArray(CHUNK_SAMPLES)
        var peak = 0f
        var lastSampleAtMs = 0L
        val startMs = System.currentTimeMillis()

        try {
            record.startRecording()

            while (samples.size < targetSamples) {
                if (System.currentTimeMillis() - startMs > timeoutMs) break

                val read = record.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) continue

                val p = engine.predict(frame, read).coerceIn(0f, 1f)
                if (p > peak) {
                    peak = p
                }

                val now = System.currentTimeMillis()
                if (peak >= DETECTION_CANDIDATE_MIN && now - lastSampleAtMs >= SAMPLE_REFRACTORY_MS) {
                    samples.add(peak)
                    peak = 0f
                    lastSampleAtMs = now
                }
            }
        } finally {
            try {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop()
                }
            } catch (_: Throwable) {
            }
            try {
                record.release()
            } catch (_: Throwable) {
            }
            try {
                engine.close()
            } catch (_: Throwable) {
            }
        }

        if (samples.isEmpty()) {
            throw IllegalStateException("No wake detections captured. Try again in a quieter room and speak clearly.")
        }

        val suggested = suggestThreshold(samples)
        Result(samples = samples, suggestedThreshold = suggested)
    }

    private fun suggestThreshold(samples: List<Float>): Float {
        val sorted = samples.sorted()
        val min = sorted.first()
        val median = sorted[sorted.size / 2]
        val candidate = (min * 0.9f + median * 0.1f) - 0.02f
        return candidate.coerceIn(0.35f, 0.85f)
    }

    private const val SAMPLE_RATE = 16_000
    private const val CHUNK_SAMPLES = 1_280
    private const val DETECTION_CANDIDATE_MIN = 0.35f
    private const val SAMPLE_REFRACTORY_MS = 1_100L
}
