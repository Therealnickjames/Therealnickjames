package com.jackassistant.app.audio

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Simple energy-based VAD.
 *
 * Computes RMS level (dBFS) per frame, tracks time since last "speech" frame, and
 * signals stop after [silenceDurationMs] of silence.
 */
class EnergyVad(
    private val sampleRateHz: Int = AudioConstants.SAMPLE_RATE_HZ,
    var silenceThresholdDbfs: Float = AudioConstants.DEFAULT_SILENCE_THRESHOLD_DBFS,
    var silenceDurationMs: Long = AudioConstants.DEFAULT_SILENCE_DURATION_MS,
) {

    init {
        require(sampleRateHz > 0) { "sampleRateHz must be > 0" }
    }

    data class Result(
        val levelDbfs: Float,
        val isSpeech: Boolean,
        val shouldStop: Boolean,
        val elapsedMs: Long,
        val silenceMs: Long,
    )

    private var totalSamples: Long = 0L
    private var lastSpeechMs: Long = 0L

    fun reset() {
        totalSamples = 0L
        lastSpeechMs = 0L
    }

    /**
     * @param pcm16Le little-endian signed PCM16 bytes
     */
    fun process(pcm16Le: ByteArray, length: Int): Result {
        require(length >= 0 && length <= pcm16Le.size) {
            "length must be between 0 and pcm16Le.size (length=$length size=${pcm16Le.size})"
        }

        val samplesInFrame = length / 2
        var sumSquares = 0.0

        var i = 0
        while (i + 1 < length) {
            val lo = pcm16Le[i].toInt() and 0xff
            val hi = pcm16Le[i + 1].toInt()
            val s = (hi shl 8) or lo
            val sample = s.toShort().toInt()
            sumSquares += (sample * sample).toDouble()
            i += 2
        }

        val rms = if (samplesInFrame > 0) sqrt(sumSquares / samplesInFrame) else 0.0
        val levelDb = rmsToDbfs(rms)

        totalSamples += samplesInFrame.toLong()
        val elapsedMs = (totalSamples * 1000L) / sampleRateHz

        val isSpeech = levelDb >= silenceThresholdDbfs
        if (isSpeech) {
            lastSpeechMs = elapsedMs
        }

        val silenceMs = (elapsedMs - lastSpeechMs).coerceAtLeast(0L)
        val shouldStop = silenceMs >= silenceDurationMs

        return Result(
            levelDbfs = levelDb,
            isSpeech = isSpeech,
            shouldStop = shouldStop,
            elapsedMs = elapsedMs,
            silenceMs = silenceMs
        )
    }

    private fun rmsToDbfs(rms: Double): Float {
        if (rms <= 0.0) return -120f
        val fullScale = 32768.0
        val ratio = (rms / fullScale).coerceAtLeast(1e-9)
        // 20 * log10(ratio) = 20 * ln(ratio) / ln(10)
        return (20.0 * ln(ratio) / ln(10.0)).toFloat()
    }
}
