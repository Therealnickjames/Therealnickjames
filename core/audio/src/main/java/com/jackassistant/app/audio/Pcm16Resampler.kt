package com.jackassistant.app.audio

import kotlin.math.roundToInt

/**
 * Pure-Kotlin, allocation-light utilities for PCM16 little-endian resampling.
 */
object Pcm16Resampler {

    /**
     * Linear interpolation resampler for PCM16 LE mono.
     *
     * - Input: 16kHz
     * - Output: 24kHz
     *
     * For 16k→24k, the output sample count is exactly 1.5× the input sample count.
     */
    fun resamplePcm16leMono16kTo24k(pcm16le: ByteArray): ByteArray {
        if (pcm16le.isEmpty()) return ByteArray(0)
        if (pcm16le.size % 2 != 0) return ByteArray(0)

        val inSampleCount = pcm16le.size / 2
        if (inSampleCount <= 0) return ByteArray(0)

        // Decode bytes to signed 16-bit samples.
        val inSamples = ShortArray(inSampleCount)
        var bi = 0
        for (si in 0 until inSampleCount) {
            val lo = pcm16le[bi].toInt() and 0xFF
            val hi = pcm16le[bi + 1].toInt() and 0xFF
            inSamples[si] = ((hi shl 8) or lo).toShort()
            bi += 2
        }

        val outSampleCount = (inSampleCount * 3) / 2
        if (outSampleCount <= 0) return ByteArray(0)

        if (inSampleCount == 1) {
            // Degenerate: just duplicate.
            val out = ByteArray(outSampleCount * 2)
            val v = inSamples[0].toInt()
            for (i in 0 until outSampleCount) {
                out[i * 2] = (v and 0xFF).toByte()
                out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            }
            return out
        }

        // Map [0, outSampleCount-1] to [0, inSampleCount-1] with endpoints aligned.
        val scale = (inSampleCount - 1).toFloat() / (outSampleCount - 1).toFloat()

        val outBytes = ByteArray(outSampleCount * 2)
        for (iOut in 0 until outSampleCount) {
            val x = iOut * scale
            val i0 = x.toInt().coerceIn(0, inSampleCount - 1)
            val i1 = (i0 + 1).coerceAtMost(inSampleCount - 1)
            val frac = x - i0

            val s0 = inSamples[i0].toInt()
            val s1 = inSamples[i1].toInt()
            val y = (s0 + (s1 - s0) * frac).roundToInt().coerceIn(-32768, 32767)

            val outIndex = iOut * 2
            outBytes[outIndex] = (y and 0xFF).toByte()
            outBytes[outIndex + 1] = ((y shr 8) and 0xFF).toByte()
        }

        return outBytes
    }
}
