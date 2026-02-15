package com.jackassistant.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Pcm16ResamplerTest {

    @Test
    fun resample16kTo24k_20msFrame_hasExpectedByteLength() {
        // 20ms at 16kHz = 320 samples = 640 bytes (PCM16)
        val input = ByteArray(SttAudioFormat.INPUT_FRAME_BYTES)

        val out = Pcm16Resampler.resamplePcm16leMono16kTo24k(input)

        // 20ms at 24kHz = 480 samples = 960 bytes
        assertEquals(SttAudioFormat.OUTPUT_FRAME_BYTES, out.size)
    }

    @Test
    fun resample16kTo24k_scalesLengthBy3Over2_forEvenSampleCounts() {
        // 1000 samples in -> 1500 samples out.
        val inSamples = 1000
        val input = ByteArray(inSamples * 2)

        val out = Pcm16Resampler.resamplePcm16leMono16kTo24k(input)

        assertEquals((inSamples * 3 / 2) * 2, out.size)
    }

    @Test
    fun resample16kTo24k_rejectsOddByteCount() {
        val input = ByteArray(7)
        val out = Pcm16Resampler.resamplePcm16leMono16kTo24k(input)
        assertTrue(out.isEmpty())
    }
}
